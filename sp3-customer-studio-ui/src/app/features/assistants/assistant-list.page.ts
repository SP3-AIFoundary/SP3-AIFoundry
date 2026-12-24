import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, ParamMap, Router, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { StateMessage } from '../../shared/state-message';
import { Page } from '../knowledge/knowledge.models';
import { AssistantApi } from './assistant.api';
import { AssistantListParams, AssistantStatusFilter, AssistantSummary } from './assistant.models';
import { ASSISTANT_FILTERS, FILTER_LABEL } from './assistant.text';
import { AssistantBadge } from './assistant-badge';

export const ASSISTANT_PAGE_SIZES: readonly number[] = [10, 20, 50, 100];

/** Reads list state from the URL, ignoring anything invalid, so a hand-edited link can never break the page. */
export function parseAssistantQuery(m: ParamMap): AssistantListParams {
  const page = Number.parseInt(m.get('page') ?? '', 10);
  const size = Number.parseInt(m.get('size') ?? '', 10);
  const status = m.get('status');
  const q = m.get('q')?.trim();
  return {
    page: Number.isInteger(page) && page > 0 ? page : 0,
    size: ASSISTANT_PAGE_SIZES.includes(size) ? size : 20,
    status: ASSISTANT_FILTERS.includes(status as AssistantStatusFilter) ? (status as AssistantStatusFilter) : 'OPEN',
    q: q ? q.slice(0, 100) : undefined,
  };
}

type Phase = 'loading' | 'ready' | 'error';

@Component({
  selector: 'app-assistant-list-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, RouterLink, StateMessage, AssistantBadge],
  templateUrl: './assistant-list.page.html',
})
export class AssistantListPage {
  private readonly api = inject(AssistantApi);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  protected readonly filters = ASSISTANT_FILTERS;
  protected readonly filterLabel = FILTER_LABEL;
  protected readonly pageSizes = ASSISTANT_PAGE_SIZES;

  protected readonly query = signal<AssistantListParams>(parseAssistantQuery(this.route.snapshot.queryParamMap));
  protected readonly phase = signal<Phase>('loading');
  protected readonly data = signal<Page<AssistantSummary> | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);

  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });
  protected readonly filtersActive = computed(() => {
    const q = this.query();
    return !!q.q || q.status !== 'OPEN';
  });
  protected readonly rangeText = computed(() => {
    const d = this.data();
    if (!d || d.totalElements === 0) return '';
    const from = d.page * d.size + 1;
    const to = Math.min(from + d.items.length - 1, d.totalElements);
    return `Showing ${from}-${to} of ${d.totalElements}`;
  });
  protected readonly liveMessage = computed(() => {
    if (this.phase() === 'loading') return 'Loading assistants';
    if (this.phase() === 'error') return 'Assistants could not be loaded';
    const d = this.data();
    return d ? `${d.totalElements} assistant${d.totalElements === 1 ? '' : 's'} found` : '';
  });

  private sub?: Subscription;
  private searchTimer?: ReturnType<typeof setTimeout>;

  constructor() {
    this.route.queryParamMap.pipe(takeUntilDestroyed()).subscribe((m) => {
      this.query.set(parseAssistantQuery(m));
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
    this.navigate({ status: value === 'OPEN' ? null : value, page: null });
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
