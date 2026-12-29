import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { StateMessage } from '../../shared/state-message';
import { LimitsEditor } from './limits-editor';
import { Plan } from './subscription.models';
import { SubscriptionAdminApi } from './subscription.api';
import { LIMIT_DEFS, LimitInputs, describeLimit, emptyInputs, limitsToInputs, overageText, parseLimitInputs } from './subscription.rules';
import { subscriptionCodeHint } from './subscription.text';

type Phase = 'loading' | 'ready' | 'error';
type Banner = { heading: string; message: string; traceId: string | null };

const CODE_PATTERN = /^[A-Z][A-Z0-9_]{1,29}$/;

/**
 * Plans (FR-SUB-001): the sets of limits a tenant can be put on. Only the internal DEFAULT plan exists until an operator
 * creates more. The server enforces permissions and rules; the page mirrors them.
 */
@Component({
  selector: 'app-plans-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, LimitsEditor, StateMessage],
  templateUrl: './plans.page.html',
})
export class PlansPage {
  private readonly api = inject(SubscriptionAdminApi);

  protected readonly defs = LIMIT_DEFS;
  protected readonly describeLimit = describeLimit;
  protected readonly overageText = overageText;

  protected readonly phase = signal<Phase>('loading');
  protected readonly plans = signal<Plan[]>([]);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });
  protected readonly banner = signal<Banner | null>(null);
  protected readonly success = signal<string | null>(null);
  protected readonly busy = signal(false);

  /** null = form closed, 'new' = creating, otherwise the id of the plan being edited. */
  protected readonly editing = signal<string | 'new' | null>(null);
  protected readonly formCode = signal('');
  protected readonly formName = signal('');
  protected readonly formDescription = signal('');
  protected readonly formLimits = signal<LimitInputs>(emptyInputs());
  protected readonly submitted = signal(false);

  protected readonly codeError = computed(() => {
    if (!this.submitted() || this.editing() !== 'new') return null;
    return CODE_PATTERN.test(this.formCode().trim()) ? null : 'Use capital letters, digits and underscores, starting with a letter (2 to 30 characters).';
  });
  protected readonly nameError = computed(() => {
    if (!this.submitted()) return null;
    const n = this.formName().trim();
    return n.length === 0 ? 'Enter a name.' : n.length > 100 ? 'The name can have at most 100 characters.' : null;
  });
  protected readonly parsed = computed(() => parseLimitInputs(this.formLimits()));
  protected readonly limitErrors = computed(() => (this.submitted() ? this.parsed().errors : {}));

  constructor() {
    this.load();
  }

  protected load(): void {
    this.phase.set('loading');
    this.problem.set(null);
    this.api.plans().subscribe({
      next: (list) => {
        this.plans.set(list);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  protected openNew(): void {
    this.resetForm('new');
  }

  protected openEdit(p: Plan): void {
    this.resetForm(p.id);
    this.formName.set(p.name);
    this.formDescription.set(p.description ?? '');
    this.formLimits.set(limitsToInputs(p.limits));
  }

  protected cancel(): void {
    this.editing.set(null);
    this.banner.set(null);
  }

  private resetForm(target: string): void {
    this.editing.set(target);
    this.formCode.set('');
    this.formName.set('');
    this.formDescription.set('');
    this.formLimits.set(emptyInputs());
    this.submitted.set(false);
    this.banner.set(null);
    this.success.set(null);
  }

  protected save(): void {
    this.submitted.set(true);
    const target = this.editing();
    if (target === null || this.nameError() || this.codeError() || Object.keys(this.parsed().errors).length > 0) return;
    const limits = this.parsed().limits;
    const description = this.formDescription().trim() || null;
    const name = this.formName().trim();
    this.busy.set(true);
    this.banner.set(null);
    if (target === 'new') {
      this.api.createPlan({ code: this.formCode().trim(), name, description, limits }).subscribe({
        next: (created) => this.saved(`Plan ${created.code} was created.`),
        error: (e: unknown) => this.failed(e),
      });
      return;
    }
    const plan = this.plans().find((p) => p.id === target);
    if (!plan) return;
    this.api.updatePlan(plan.id, plan.version, { name, description, limits }).subscribe({
      next: (updated) => this.saved(`Plan ${updated.code} was saved.`),
      error: (e: unknown) => this.failed(e),
    });
  }

  protected setStatus(p: Plan, status: 'ACTIVE' | 'RETIRED'): void {
    this.busy.set(true);
    this.banner.set(null);
    this.success.set(null);
    this.api.updatePlan(p.id, p.version, { status }).subscribe({
      next: (updated) => this.saved(status === 'RETIRED' ? `Plan ${updated.code} was retired.` : `Plan ${updated.code} is active again.`),
      error: (e: unknown) => this.failed(e),
    });
  }

  private saved(message: string): void {
    this.busy.set(false);
    this.editing.set(null);
    this.success.set(message);
    this.load();
  }

  private failed(e: unknown): void {
    this.busy.set(false);
    const problem = toApiProblem(e);
    const v = describeProblem(problem);
    const stale = problem.code === 'SUBSCRIPTION_VERSION_CONFLICT';
    this.banner.set({ heading: v.heading, message: subscriptionCodeHint(problem.code) ?? v.message, traceId: problem.traceId });
    if (stale) this.load();
  }
}
