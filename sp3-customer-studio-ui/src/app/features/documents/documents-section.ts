import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, computed, effect, inject, input, signal, untracked } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { ProblemView, describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { NoticeService } from '../../shared/notice.service';
import { StateMessage } from '../../shared/state-message';
import { StatusBadge } from '../../shared/status-badge';
import { DocumentApi } from './document.api';
import { DocListParams, DocumentPage, DocumentStatusFilter } from './document.models';
import { ACCEPT_ATTRIBUTE, DOC_FILTER_LABEL, DOC_STATUSES, POLL_MILLIS, checkFile, documentProblemView, formatBytes, isAwaitingIndex, isInProgress, typeLabel } from './document.text';
import { ProcessingBadge } from './processing-badge';

type Phase = 'loading' | 'ready' | 'error';
type Banner = ProblemView & { traceId: string | null };

/** The documents of one knowledge base: list, filter, upload. Refreshes itself while any document is still being processed. */
@Component({
  selector: 'app-documents-section',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, RouterLink, StateMessage, StatusBadge, ProcessingBadge],
  templateUrl: './documents-section.html',
})
export class DocumentsSection {
  private readonly api = inject(DocumentApi);
  private readonly notice = inject(NoticeService);
  private readonly session = inject(SessionService);

  readonly kbId = input.required<string>();
  /** Uploads are only offered while the knowledge base is active. */
  readonly kbActive = input<boolean>(true);
  /** True while the knowledge base is indexing its documents: READY documents are then expected to become INDEXED, so the list keeps refreshing. */
  readonly indexing = input<boolean>(false);

  protected readonly accept = ACCEPT_ATTRIBUTE;
  protected readonly statuses = DOC_STATUSES;
  protected readonly filterLabel = DOC_FILTER_LABEL;
  protected readonly typeLabel = typeLabel;
  protected readonly formatBytes = formatBytes;

  protected readonly canRead = computed(() => this.session.hasAny('TENANT_DOC_READ', 'TENANT_DOC_MANAGE'));
  protected readonly canManage = computed(() => this.session.has('TENANT_DOC_MANAGE'));

  protected readonly query = signal<DocListParams>({ page: 0, size: 20, status: 'ACTIVE' });
  protected readonly phase = signal<Phase>('loading');
  protected readonly data = signal<DocumentPage | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly uploading = signal(false);
  protected readonly banner = signal<Banner | null>(null);

  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });
  protected readonly filtersActive = computed(() => !!this.query().q || this.query().status !== 'ACTIVE');
  protected readonly liveMessage = computed(() => {
    if (this.phase() === 'loading') return 'Loading documents';
    if (this.phase() === 'error') return 'Documents could not be loaded';
    const d = this.data();
    return d ? `${d.totalElements} document${d.totalElements === 1 ? '' : 's'} found` : '';
  });

  private sub?: Subscription;
  private pollTimer?: ReturnType<typeof setTimeout>;
  private searchTimer?: ReturnType<typeof setTimeout>;

  constructor() {
    effect(() => {
      this.kbId();
      untracked(() => {
        if (this.canRead()) this.load();
      });
    });
    // Indexing starting (a model was chosen or a re-index began): refresh once so READY rows start being followed.
    effect(() => {
      const active = this.indexing();
      untracked(() => {
        if (active && this.phase() === 'ready') this.fetch(false);
      });
    });
    inject(DestroyRef).onDestroy(() => {
      this.sub?.unsubscribe();
      clearTimeout(this.pollTimer);
      clearTimeout(this.searchTimer);
    });
  }

  protected load(): void {
    this.fetch(true);
  }

  /** {@code visible} shows the loading state; the background refresh keeps the table on screen. */
  private fetch(visible: boolean): void {
    this.sub?.unsubscribe();
    clearTimeout(this.pollTimer);
    if (visible) {
      this.phase.set('loading');
      this.problem.set(null);
    }
    this.sub = this.api.list(this.kbId(), this.query()).subscribe({
      next: (page) => {
        if (page.items.length === 0 && page.totalElements > 0 && this.query().page > 0) {
          this.goToPage(Math.max(page.totalPages - 1, 0));
          return;
        }
        this.data.set(page);
        this.problem.set(null);
        this.phase.set('ready');
        const waitingForIndex = this.indexing() && page.items.some((d) => isAwaitingIndex(d.currentVersion?.processingStatus));
        if (waitingForIndex || page.items.some((d) => isInProgress(d.currentVersion?.processingStatus))) {
          this.pollTimer = setTimeout(() => this.fetch(false), POLL_MILLIS);
        }
      },
      error: (e: unknown) => {
        if (visible || this.phase() !== 'ready') {
          this.problem.set(toApiProblem(e));
          this.phase.set('error');
        }
      },
    });
  }

  protected onSearch(value: string): void {
    clearTimeout(this.searchTimer);
    this.searchTimer = setTimeout(() => this.change({ q: value.trim() || undefined, page: 0 }), 300);
  }

  protected onStatus(value: string): void {
    this.change({ status: value as DocumentStatusFilter, page: 0 });
  }

  protected clearFilters(): void {
    this.change({ q: undefined, status: 'ACTIVE', page: 0 });
  }

  protected goToPage(page: number): void {
    this.change({ page });
  }

  private change(patch: Partial<DocListParams>): void {
    this.query.update((q) => ({ ...q, ...patch }));
    this.load();
  }

  protected onFileChosen(input: HTMLInputElement): void {
    const file = input.files?.[0];
    input.value = '';
    if (!file) return;
    this.banner.set(null);
    const message = checkFile(file);
    if (message) {
      this.banner.set({ kind: 'error', heading: 'This file cannot be uploaded', message, traceId: null });
      return;
    }
    this.uploading.set(true);
    this.api.upload(this.kbId(), file).subscribe({
      next: (doc) => {
        this.uploading.set(false);
        this.notice.show('success', `${doc.fileName} was uploaded and will be processed shortly.`);
        this.load();
      },
      error: (e: unknown) => {
        this.uploading.set(false);
        const p = toApiProblem(e);
        this.banner.set({ ...documentProblemView(p), traceId: p.traceId });
      },
    });
  }
}
