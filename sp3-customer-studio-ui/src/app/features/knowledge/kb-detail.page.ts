import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, ElementRef, computed, effect, inject, input, signal, untracked, viewChild } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { ProblemView, describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { NoticeService } from '../../shared/notice.service';
import { StateMessage } from '../../shared/state-message';
import { StatusBadge } from '../../shared/status-badge';
import { DocumentsSection } from '../documents/documents-section';
import { EmbeddingPanel } from './embedding-panel';
import { KnowledgeApi } from './knowledge.api';
import { KnowledgeBase } from './knowledge.models';
import { kbProblemView } from './knowledge.text';

type Phase = 'loading' | 'ready' | 'error';
type Action = 'archive' | 'restore';
type Banner = ProblemView & { traceId: string | null; stale: boolean };

@Component({
  selector: 'app-kb-detail-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, RouterLink, StateMessage, StatusBadge, DocumentsSection, EmbeddingPanel],
  templateUrl: './kb-detail.page.html',
})
export class KbDetailPage {
  private readonly api = inject(KnowledgeApi);
  private readonly notice = inject(NoticeService);
  private readonly session = inject(SessionService);

  readonly kbId = input.required<string>({ alias: 'id' });

  protected readonly canManage = computed(() => this.session.has('TENANT_KB_MANAGE'));
  protected readonly phase = signal<Phase>('loading');
  protected readonly kb = signal<KnowledgeBase | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });

  private readonly dialog = viewChild<ElementRef<HTMLDialogElement>>('confirmDialog');
  protected readonly pending = signal<Action | null>(null);
  protected readonly dialogBanner = signal<Banner | null>(null);
  protected readonly submitting = signal(false);
  /** True while documents of this base are being indexed; the documents list then keeps refreshing. */
  protected readonly indexing = signal(false);

  private sub?: Subscription;

  constructor() {
    effect(() => {
      const id = this.kbId();
      untracked(() => this.load(id));
    });
  }

  protected reload(): void {
    this.load(this.kbId());
  }

  private load(id: string): void {
    this.sub?.unsubscribe();
    this.phase.set('loading');
    this.problem.set(null);
    this.sub = this.api.get(id).subscribe({
      next: (kb) => {
        this.kb.set(kb);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  /** The embedding panel changed the knowledge base: keep the version used for If-Match current. */
  protected onVersionChange(version: number): void {
    this.kb.update((k) => (k ? { ...k, version } : k));
  }

  protected open(action: Action): void {
    this.pending.set(action);
    this.dialogBanner.set(null);
    this.dialog()?.nativeElement.showModal();
  }

  protected cancel(): void {
    this.dialog()?.nativeElement.close();
  }

  /** Fired for Cancel, Escape and after a successful change alike. */
  protected onDialogClosed(): void {
    this.pending.set(null);
  }

  protected confirm(): void {
    const kb = this.kb();
    const action = this.pending();
    if (!kb || !action) return;
    this.dialogBanner.set(null);
    this.submitting.set(true);
    const call =
      action === 'archive'
        ? this.api.archive(kb.knowledgeBaseId, kb.version)
        : this.api.restore(kb.knowledgeBaseId, kb.version);
    call.subscribe({
      next: (updated) => {
        this.submitting.set(false);
        this.kb.set(updated);
        this.notice.show('success', action === 'archive' ? 'Knowledge base archived.' : 'Knowledge base restored.');
        this.dialog()?.nativeElement.close();
      },
      error: (e: unknown) => {
        this.submitting.set(false);
        const p = toApiProblem(e);
        this.dialogBanner.set({ ...kbProblemView(p), traceId: p.traceId });
      },
    });
  }

  /** After a stale-data conflict: close the dialog and reload the knowledge base. */
  protected reloadAfterConflict(): void {
    this.dialog()?.nativeElement.close();
    this.reload();
  }
}
