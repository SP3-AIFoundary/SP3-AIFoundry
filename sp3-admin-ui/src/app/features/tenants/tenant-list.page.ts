import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, ParamMap, Router, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { StateMessage } from '../../shared/state-message';
import { StatusBadge } from '../../shared/status-badge';
import { Page, SortField, Tenant, TenantListParams, TenantStatus } from './tenant.models';
import { STATUS_LABEL, TENANT_STATUSES } from './tenant.status';
import { TenantApi } from './tenant.api';

export const PAGE_SIZES: readonly number[] = [10, 20, 50, 100];
export const DEFAULT_SORT = 'createdAt,desc';
const SORT_FIELDS: readonly SortField[] = ['name', 'slug', 'status', 'createdAt', 'updatedAt'];
const DATE_RE = /^\d{4}-\d{2}-\d{2}$/;

/** Reads list state from the URL, ignoring anything invalid, so a hand-edited link can never break the page. */
export function parseListQuery(m: ParamMap): TenantListParams {
  const page = Number.parseInt(m.get('page') ?? '', 10);
  const size = Number.parseInt(m.get('size') ?? '', 10);
  const [field, dir] = (m.get('sort') ?? '').split(',');
  const validSort = SORT_FIELDS.includes(field as SortField) && (dir === 'asc' || dir === 'desc');
  const status = m.get('status');
  const from = m.get('createdFrom');
  const to = m.get('createdTo');
  const q = m.get('q')?.trim();
  return {
    page: Number.isInteger(page) && page > 0 ? page : 0,
    size: PAGE_SIZES.includes(size) ? size : 20,
    sort: validSort ? `${field},${dir}` : DEFAULT_SORT,
    status: TENANT_STATUSES.includes(status as TenantStatus) ? (status as TenantStatus) : undefined,
    q: q ? q.slice(0, 100) : undefined,
    createdFrom: from && DATE_RE.test(from) ? from : undefined,
    createdTo: to && DATE_RE.test(to) ? to : undefined,
  };
}

type Phase = 'loading' | 'ready' | 'error';

@Component({
  selector: 'app-tenant-list-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, RouterLink, StateMessage, StatusBadge],
  templateUrl: './tenant-list.page.html',
})
export class TenantListPage {
  private readonly api = inject(TenantApi);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  protected readonly statuses = TENANT_STATUSES;
  protected readonly statusLabel = STATUS_LABEL;
  protected readonly pageSizes = PAGE_SIZES;
  protected readonly columns: readonly { field: SortField; label: string }[] = [
    { field: 'name', label: 'Name' },
    { field: 'slug', label: 'Slug' },
    { field: 'status', label: 'Status' },
    { field: 'createdAt', label: 'Created' },
    { field: 'updatedAt', label: 'Updated' },
  ];

  protected readonly query = signal<TenantListParams>(parseListQuery(this.route.snapshot.queryParamMap));
  protected readonly phase = signal<Phase>('loading');
  protected readonly data = signal<Page<Tenant> | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);

  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });
  protected readonly filtersActive = computed(() => {
    const q = this.query();
    return !!(q.q || q.status || q.createdFrom || q.createdTo);
  });
  protected readonly sortField = computed(() => this.query().sort.split(',')[0]);
  protected readonly sortDir = computed(() => this.query().sort.split(',')[1]);
  protected readonly rangeText = computed(() => {
    const d = this.data();
    if (!d || d.totalElements === 0) return '';
    const from = d.page * d.size + 1;
    const to = Math.min(from + d.items.length - 1, d.totalElements);
    return `Showing ${from}-${to} of ${d.totalElements}`;
  });
  /** Announced politely to screen readers after each load. */
  protected readonly liveMessage = computed(() => {
    if (this.phase() === 'loading') return 'Loading tenants';
    if (this.phase() === 'error') return 'Tenants could not be loaded';
    const d = this.data();
    return d ? `${d.totalElements} tenant${d.totalElements === 1 ? '' : 's'} found` : '';
  });

  private sub?: Subscription;
  private searchTimer?: ReturnType<typeof setTimeout>;

  constructor() {
    this.route.queryParamMap.pipe(takeUntilDestroyed()).subscribe((m) => {
      this.query.set(parseListQuery(m));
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
          // The requested page no longer exists (e.g. tenants were removed from view): jump to the last one.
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
    this.navigate({ status: value || null, page: null });
  }

  protected onFrom(value: string): void {
    this.navigate({ createdFrom: value || null, page: null });
  }

  protected onTo(value: string): void {
    this.navigate({ createdTo: value || null, page: null });
  }

  protected onSize(value: string): void {
    this.navigate({ size: value === '20' ? null : value, page: null });
  }

  protected clearFilters(): void {
    this.navigate({ q: null, status: null, createdFrom: null, createdTo: null, page: null });
  }

  protected toggleSort(field: SortField): void {
    const dir = this.sortField() === field && this.sortDir() === 'asc' ? 'desc' : 'asc';
    const next = `${field},${dir}`;
    this.navigate({ sort: next === DEFAULT_SORT ? null : next, page: null });
  }

  protected ariaSort(field: SortField): 'ascending' | 'descending' | 'none' {
    if (this.sortField() !== field) return 'none';
    return this.sortDir() === 'asc' ? 'ascending' : 'descending';
  }

  protected goToPage(page: number): void {
    this.navigate({ page: page > 0 ? page : null });
  }

  private navigate(patch: Record<string, string | number | null>): void {
    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams: patch,
      queryParamsHandling: 'merge',
    });
  }
}
