import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { StateMessage } from '../../shared/state-message';
import { AuditAdminApi } from './audit.api';
import { BoundsView } from './audit.models';
import { BoundInputs, boundsToInputs, describeBound, parseBounds } from './audit.rules';
import { governanceCodeHint } from './audit.text';

type Phase = 'loading' | 'ready' | 'error';

/**
 * Platform bounds for retention periods (EPIC-11, decision E-09). A tenant owner chooses how long a tenant keeps conversations and usage
 * records, inside these bounds. Both bounds start empty: the platform has not decided any period. A bound never deletes or changes a
 * period a tenant already set; it applies when the tenant next sets one.
 */
@Component({
  selector: 'app-governance-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, StateMessage],
  templateUrl: './governance.page.html',
})
export class GovernancePage {
  private readonly api = inject(AuditAdminApi);
  private readonly session = inject(SessionService);

  protected readonly describeBound = describeBound;
  protected readonly canManage = computed(() => this.session.has('PLATFORM_GOVERNANCE_MANAGE'));
  protected readonly phase = signal<Phase>('loading');
  protected readonly data = signal<BoundsView | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });

  protected readonly editing = signal(false);
  protected readonly inputs = signal<BoundInputs>({ conversationMin: '', conversationMax: '', usageMin: '', usageMax: '' });
  protected readonly submitted = signal(false);
  protected readonly parsed = computed(() => parseBounds(this.inputs()));
  protected readonly errors = computed(() => (this.submitted() ? this.parsed().errors : {}));
  protected readonly busy = signal(false);
  protected readonly banner = signal<{ heading: string; message: string; traceId: string | null } | null>(null);
  protected readonly success = signal<string | null>(null);

  constructor() {
    this.load();
  }

  protected load(): void {
    this.phase.set('loading');
    this.problem.set(null);
    this.api.bounds().subscribe({
      next: (d) => {
        this.data.set(d);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  protected edit(): void {
    const d = this.data();
    if (!d) return;
    this.inputs.set(boundsToInputs(d.bounds));
    this.submitted.set(false);
    this.banner.set(null);
    this.success.set(null);
    this.editing.set(true);
  }

  protected cancel(): void {
    this.editing.set(false);
    this.banner.set(null);
  }

  protected set(key: keyof BoundInputs, value: string): void {
    this.inputs.update((i) => ({ ...i, [key]: value }));
  }

  protected save(): void {
    const d = this.data();
    this.submitted.set(true);
    const bounds = this.parsed().bounds;
    if (!d || !bounds) return;
    this.busy.set(true);
    this.banner.set(null);
    this.api.setBounds(d.version, bounds).subscribe({
      next: (updated) => {
        this.busy.set(false);
        this.data.set(updated);
        this.editing.set(false);
        this.success.set('The bounds were saved. Periods that tenants already set are unchanged.');
      },
      error: (e: unknown) => {
        this.busy.set(false);
        const problem = toApiProblem(e);
        const v = describeProblem(problem);
        this.banner.set({ heading: v.heading, message: governanceCodeHint(problem.code) ?? v.message, traceId: problem.traceId });
      },
    });
  }
}
