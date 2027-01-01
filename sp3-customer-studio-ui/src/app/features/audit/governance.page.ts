import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { forkJoin } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { StateMessage } from '../../shared/state-message';
import { AuditApi } from './audit.api';
import { LegalHoldView, RetentionView } from './audit.models';
import { RetentionInputs, describeBound, describeDays, parseRetention } from './audit.rules';
import { governanceCodeHint } from './audit.text';

type Phase = 'loading' | 'ready' | 'error';
interface Banner {
  heading: string;
  message: string;
  traceId: string | null;
}

/**
 * Retention periods and legal hold for the tenant (EPIC-11). Every period starts empty, which means "keep everything": the platform
 * never picks a period for you. A legal hold set by the platform stops every deletion, and so does one placed here.
 */
@Component({
  selector: 'app-governance-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, StateMessage],
  templateUrl: './governance.page.html',
})
export class GovernancePage {
  private readonly api = inject(AuditApi);
  private readonly session = inject(SessionService);

  protected readonly describeBound = describeBound;
  protected readonly describeDays = describeDays;
  protected readonly canManage = computed(() => this.session.has('TENANT_GOVERNANCE_MANAGE'));
  protected readonly phase = signal<Phase>('loading');
  protected readonly retention = signal<RetentionView | null>(null);
  protected readonly hold = signal<LegalHoldView | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });

  // retention form
  protected readonly editing = signal(false);
  protected readonly inputs = signal<RetentionInputs>({ conversationDays: '', usageRecordDays: '' });
  protected readonly submitted = signal(false);
  protected readonly parsed = computed(() => {
    const r = this.retention();
    const empty = { minDays: null, maxDays: null };
    return parseRetention(this.inputs(), r?.bounds.conversation ?? empty, r?.bounds.usageRecord ?? empty);
  });
  protected readonly errors = computed(() => (this.submitted() ? this.parsed().errors : {}));

  // legal hold form
  protected readonly placing = signal(false);
  protected readonly confirmLift = signal(false);
  protected readonly reason = signal('');
  protected readonly reasonSubmitted = signal(false);
  protected readonly reasonError = computed(() => {
    if (!this.reasonSubmitted()) return null;
    const r = this.reason().trim();
    if (r === '') return 'A reason is required.';
    if (r.length > 500) return 'At most 500 characters.';
    return null;
  });

  protected readonly busy = signal(false);
  protected readonly banner = signal<Banner | null>(null);
  protected readonly success = signal<string | null>(null);

  constructor() {
    this.load();
  }

  protected load(): void {
    this.phase.set('loading');
    this.problem.set(null);
    forkJoin({ retention: this.api.retention(), hold: this.api.legalHold() }).subscribe({
      next: ({ retention, hold }) => {
        this.retention.set(retention);
        this.hold.set(hold);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  // ---- retention ----
  protected editRetention(): void {
    const r = this.retention();
    if (!r) return;
    this.inputs.set({
      conversationDays: r.conversationDays === null ? '' : String(r.conversationDays),
      usageRecordDays: r.usageRecordDays === null ? '' : String(r.usageRecordDays),
    });
    this.submitted.set(false);
    this.reset();
    this.editing.set(true);
  }

  protected set(key: keyof RetentionInputs, value: string): void {
    this.inputs.update((i) => ({ ...i, [key]: value }));
  }

  protected saveRetention(): void {
    const r = this.retention();
    this.submitted.set(true);
    const body = this.parsed().body;
    if (!r || !body) return;
    this.busy.set(true);
    this.banner.set(null);
    this.api.setRetention(r.version, body).subscribe({
      next: (updated) => {
        this.busy.set(false);
        this.retention.set(updated);
        this.editing.set(false);
        this.success.set('The retention periods were saved.');
      },
      error: (e: unknown) => this.fail(e),
    });
  }

  // ---- legal hold ----
  protected startPlace(): void {
    this.reset();
    this.reason.set('');
    this.reasonSubmitted.set(false);
    this.placing.set(true);
  }

  protected startLift(): void {
    this.reset();
    this.confirmLift.set(true);
  }

  protected cancel(): void {
    this.reset();
  }

  protected place(): void {
    this.reasonSubmitted.set(true);
    if (this.reasonError() !== null) return;
    this.sendHold({ active: true, reason: this.reason().trim() }, 'The legal hold was placed. Nothing is deleted automatically or permanently until it is lifted.');
  }

  protected lift(): void {
    this.sendHold({ active: false, reason: null }, 'The legal hold was lifted.');
  }

  private sendHold(body: { active: boolean; reason: string | null }, done: string): void {
    const h = this.hold();
    if (!h) return;
    this.busy.set(true);
    this.banner.set(null);
    this.api.setLegalHold(h.version, body).subscribe({
      next: (updated) => {
        this.busy.set(false);
        this.hold.set(updated);
        this.placing.set(false);
        this.confirmLift.set(false);
        this.success.set(done);
      },
      error: (e: unknown) => this.fail(e),
    });
  }

  private reset(): void {
    this.editing.set(false);
    this.placing.set(false);
    this.confirmLift.set(false);
    this.banner.set(null);
    this.success.set(null);
  }

  private fail(e: unknown): void {
    this.busy.set(false);
    const problem = toApiProblem(e);
    const v = describeProblem(problem);
    this.banner.set({ heading: v.heading, message: governanceCodeHint(problem.code) ?? v.message, traceId: problem.traceId });
  }
}
