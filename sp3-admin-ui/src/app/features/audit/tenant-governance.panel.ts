import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, effect, inject, input, signal, untracked } from '@angular/core';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { StateMessage } from '../../shared/state-message';
import { Tenant } from '../tenants/tenant.models';
import { AuditAdminApi } from './audit.api';
import { TenantGovernance } from './audit.models';
import { describeBound, describeDays } from './audit.rules';
import { governanceCodeHint } from './audit.text';

type Phase = 'loading' | 'ready' | 'error';

/**
 * "Retention and legal hold" section of the tenant page (EPIC-11). Operators with PLATFORM_GOVERNANCE_MANAGE can place or lift the hold;
 * those with PLATFORM_AUDIT_READ can look. A hold stops every purge and permanent deletion for the tenant until it is lifted.
 */
@Component({
  selector: 'app-tenant-governance-panel',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, StateMessage],
  templateUrl: './tenant-governance.panel.html',
})
export class TenantGovernancePanel {
  private readonly api = inject(AuditAdminApi);
  private readonly session = inject(SessionService);

  readonly tenant = input.required<Tenant>();

  protected readonly describeBound = describeBound;
  protected readonly describeDays = describeDays;
  protected readonly canRead = computed(() => this.session.hasAny('PLATFORM_GOVERNANCE_MANAGE', 'PLATFORM_AUDIT_READ'));
  protected readonly canManage = computed(() => this.session.has('PLATFORM_GOVERNANCE_MANAGE'));
  protected readonly phase = signal<Phase>('loading');
  protected readonly data = signal<TenantGovernance | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });

  protected readonly placing = signal(false);
  protected readonly confirmLift = signal(false);
  protected readonly reason = signal('');
  protected readonly submitted = signal(false);
  protected readonly reasonError = computed(() => {
    if (!this.submitted()) return null;
    const r = this.reason().trim();
    if (r === '') return 'A reason is required.';
    if (r.length > 500) return 'At most 500 characters.';
    return null;
  });
  protected readonly busy = signal(false);
  protected readonly banner = signal<{ heading: string; message: string; traceId: string | null } | null>(null);
  protected readonly success = signal<string | null>(null);

  constructor() {
    effect(() => {
      const id = this.tenant().tenantId;
      untracked(() => {
        if (this.canRead()) this.load(id);
      });
    });
  }

  protected load(tenantId: string = this.tenant().tenantId): void {
    this.phase.set('loading');
    this.problem.set(null);
    this.api.tenantGovernance(tenantId).subscribe({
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

  protected startPlace(): void {
    this.reason.set('');
    this.submitted.set(false);
    this.banner.set(null);
    this.success.set(null);
    this.confirmLift.set(false);
    this.placing.set(true);
  }

  protected startLift(): void {
    this.banner.set(null);
    this.success.set(null);
    this.placing.set(false);
    this.confirmLift.set(true);
  }

  protected cancel(): void {
    this.placing.set(false);
    this.confirmLift.set(false);
    this.banner.set(null);
  }

  protected place(): void {
    this.submitted.set(true);
    if (this.reasonError() !== null) return;
    this.send({ active: true, reason: this.reason().trim() }, 'The legal hold was placed. Nothing of this tenant is purged or permanently deleted until it is lifted.');
  }

  protected lift(): void {
    this.send({ active: false, reason: null }, 'The legal hold was lifted.');
  }

  private send(body: { active: boolean; reason: string | null }, done: string): void {
    const d = this.data();
    if (!d) return;
    this.busy.set(true);
    this.banner.set(null);
    this.api.setLegalHold(this.tenant().tenantId, d.legalHold.version, body).subscribe({
      next: (hold) => {
        this.busy.set(false);
        this.data.set({ ...d, legalHold: hold });
        this.placing.set(false);
        this.confirmLift.set(false);
        this.success.set(done);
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
