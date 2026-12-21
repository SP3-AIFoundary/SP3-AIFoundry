import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, ParamMap, Router, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { StateMessage } from '../../shared/state-message';
import { StatusBadge } from '../../shared/status-badge';
import { KbListParams, KbStatusFilter, KnowledgeBase, Page } from './knowledge.models';
import { KnowledgeApi } from './knowledge.api';
import { FILTER_LABEL, KB_STATUSES } from './knowledge.text';

export const PAGE_SIZES: readonly number[] = [10, 20, 50, 100];

/** Reads list state from the URL, ignoring anything invalid, so a hand-edited link can never break the page. */
export function parseKbQuery(m: ParamMap): KbListParams {
  const page = Number.parseInt(m.get('page') ?? '', 10);
  const size = Number.parseInt(m.get('size') ?? '', 10);
  const status = m.get('status');
  const q = m.get('q')?.trim();
  return {
    page: Number.isInteger(page) && page > 0 ? page : 0,
    size: PAGE_SIZES.includes(size) ? size : 20,
    status: KB_STATUSES.includes(status as KbStatusFilter) ? (status as KbStatusFilter) : 'ACTIVE',
    q: q ? q.slice(0, 100) : undefined,
  };
}

type Phase = 'loading' | 'ready' | 'error';

@Component({
  selector: 'app-kb-list-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, RouterLink, StateMessage, StatusBadge],
  templateUrl: './kb-list.page.html',
})
export class KbListPage {
  private readonly api = inject(KnowledgeApi);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly session = inject(SessionService);

  protected readonly statuses = KB_STATUSES;
  protected readonly filterLabel = FILTER_LABEL;
  protected readonly pageSizes = PAGE_SIZES;
  protected readonly canManage = computed(() => this.session.has('TENANT_KB_MANAGE'));

  protected readonly query = signal<KbListParams>(parseKbQuery(this.route.snapshot.queryParamMap));
  protected readonly phase = signal<Phase>('loading');
  protected readonly data = signal<Page<KnowledgeBase> | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);

  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });
  /** Anything other than the default view (active bases, no search text). */
  protected readonly filtersActive = computed(() => {
    const q = this.query();
    return !!q.q || q.status !== 'ACTIVE';
  });
  protected readonly rangeText = computed(() => {
    const d = this.data();
    if (!d || d.totalElements === 0) return '';
    const from = d.page * d.size + 1;
    const to = Math.min(from + d.items.length - 1, d.totalElements);
    return `Showing ${from}-${to} of ${d.totalElements}`;
  });
  /** Announced politely to screen readers after each load. */
  protected readonly liveMessage = computed(() => {
    if (this.phase() === 'loading') return 'Loading knowledge bases';
    if (this.phase() === 'error') return 'Knowledge bases could not be loaded';
    const d = this.data();
    return d ? `${d.totalElements} knowledge base${d.totalElements === 1 ? '' : 's'} found` : '';
  });

  private sub?: Subscription;
  private searchTimer?: ReturnType<typeof setTimeout>;

  constructor() {
    this.route.queryParamMap.pipe(takeUntilDestroyed()).subscribe((m) => {
      this.query.set(parseKbQuery(m));
      this.load();
    });
    inject(DestroyRef).onDestroy(() => {
      this.sub?.unsubscribe();
      clearTimeout(this.searchTimer);
    });
  }

  protected load(): void {
    this.sub?.unsubscribe();
    this.phase.set('loading');
    this.problem.set(null);
    this.sub = this.api.list(this.query()).subscribe({
      next: (page) => {
        if (page.items.length === 0 && page.totalElements > 0 && this.query().page > 0) {
          // The requested page no longer exists: jump to the last one.
          this.goToPage(Math.max(page.totalPages - 1, 0));
          return;
        }
        this.data.set(page);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  protected onSearch(value: string): void {
    clearTimeout(this.searchTimer);
    this.searchTimer = setTimeout(() => this.navigate({ q: value.trim() || null, page: null }), 300);
  }

  protected onStatus(value: string): void {
    this.navigate({ status: value === 'ACTIVE' ? null : value, page: null });
  }

  protected onSize(value: string): void {
    this.navigate({ size: value === '20' ? null : value, page: null });
  }

  protected clearFilters(): void {
    this.navigate({ q: null, status: null, page: null });
  }

  protected goToPage(page: number): void {
    this.navigate({ page: page > 0 ? page : null });
  }

  private navigate(patch: Record<string, string | number | null>): void {
    void this.router.navigate([], { relativeTo: this.route, queryParams: patch, queryParamsHandling: 'merge' });
  }
}
