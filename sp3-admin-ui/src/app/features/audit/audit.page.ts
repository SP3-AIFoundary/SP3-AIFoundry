import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { StateMessage } from '../../shared/state-message';
import { AuditAdminApi } from './audit.api';
import { AuditEntry, AuditOutcome, AuditQuery } from './audit.models';
import { detailLines, isUuid, toPeriod } from './audit.rules';
import { ACTOR_LABEL, OUTCOME_LABEL } from './audit.text';

type Phase = 'loading' | 'ready' | 'error';

/**
 * Platform audit trail (FR-AUD). Reading a tenant's trail is itself audited and the tenant can see that it happened.
 * Entries hold ids, codes and counts only; people appear by display name.
 */
@Component({
  selector: 'app-audit-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, StateMessage],
  templateUrl: './audit.page.html',
})
export class AuditPage {
  private readonly api = inject(AuditAdminApi);

  protected readonly outcomeLabel = OUTCOME_LABEL;
  protected readonly actorLabel = ACTOR_LABEL;
  protected readonly outcomes: AuditOutcome[] = ['SUCCESS', 'FAILURE', 'DENIED'];
  protected readonly lines = detailLines;

  protected readonly tenantId = signal('');
  protected readonly from = signal('');
  protected readonly to = signal('');
  protected readonly action = signal('');
  protected readonly outcome = signal<AuditOutcome | ''>('');
  protected readonly resourceType = signal('');
  protected readonly resourceId = signal('');
  protected readonly actions = signal<string[]>([]);

  protected readonly phase = signal<Phase>('loading');
  protected readonly entries = signal<AuditEntry[]>([]);
  protected readonly nextCursor = signal<string | null>(null);
  protected readonly loadingMore = signal(false);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly formError = signal<string | null>(null);
  protected readonly exporting = signal(false);
  protected readonly exportNote = signal<string | null>(null);
  protected readonly exportError = signal<string | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });
  private query: AuditQuery = {};

  constructor() {
    this.api.actions().subscribe({ next: (a) => this.actions.set(a), error: () => this.actions.set([]) });
    this.search();
  }

  /** Reads the form; returns null (and shows why) when it is not valid. */
  private readForm(): AuditQuery | null {
    this.formError.set(null);
    const tenant = this.tenantId().trim();
    if (tenant && !isUuid(tenant)) {
      this.formError.set('The tenant ID must look like 3f2c0b9e-1a2b-4c3d-8e4f-0123456789ab.');
      return null;
    }
    const period = toPeriod(this.from(), this.to());
    if (period.error) {
      this.formError.set(period.error);
      return null;
    }
    return {
      tenantId: tenant,
      from: period.from,
      to: period.to,
      action: this.action(),
      outcome: this.outcome(),
      resourceType: this.resourceType(),
      resourceId: this.resourceId(),
    };
  }

  protected search(): void {
    const q = this.readForm();
    if (!q) return;
    this.query = q;
    this.phase.set('loading');
    this.problem.set(null);
    this.exportNote.set(null);
    this.exportError.set(null);
    this.api.list(q, null).subscribe({
      next: (page) => {
        this.entries.set(page.items);
        this.nextCursor.set(page.nextCursor);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  protected more(): void {
    const cursor = this.nextCursor();
    if (!cursor || this.loadingMore()) return;
    this.loadingMore.set(true);
    this.api.list(this.query, cursor).subscribe({
      next: (page) => {
        this.entries.update((e) => [...e, ...page.items]);
        this.nextCursor.set(page.nextCursor);
        this.loadingMore.set(false);
      },
      error: (e: unknown) => {
        this.loadingMore.set(false);
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  protected exportCsv(): void {
    const q = this.readForm();
    if (!q || this.exporting()) return;
    this.exporting.set(true);
    this.exportNote.set(null);
    this.exportError.set(null);
    this.api.exportCsv(q).subscribe({
      next: (r) => {
        this.exporting.set(false);
        save(r.blob, 'audit-trail.csv');
        this.exportNote.set(
          r.truncated
            ? `The file holds the newest ${r.rows} entries. More entries matched; narrow the period or the filters to get the rest.`
            : `The file holds ${r.rows} entries.`,
        );
      },
      error: (e: unknown) => {
        this.exporting.set(false);
        const v = describeProblem(toApiProblem(e));
        this.exportError.set(`${v.heading}. ${v.message}`);
      },
    });
  }

  protected clear(): void {
    this.tenantId.set('');
    this.from.set('');
    this.to.set('');
    this.action.set('');
    this.outcome.set('');
    this.resourceType.set('');
    this.resourceId.set('');
    this.search();
  }

  protected setOutcome(value: string): void {
    this.outcome.set(value === 'SUCCESS' || value === 'FAILURE' || value === 'DENIED' ? value : '');
  }

  protected actor(e: AuditEntry): string {
    return e.actorName?.trim() ? e.actorName : ACTOR_LABEL[e.actorKind];
  }
}

/** Gives the browser the file. A real anchor click, so it works in every browser without extra libraries. */
function save(blob: Blob, name: string): void {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = name;
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
}
