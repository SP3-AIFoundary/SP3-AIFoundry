import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, ElementRef, computed, effect, inject, input, signal, untracked, viewChild } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { ProblemView, describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { NoticeService } from '../../shared/notice.service';
import { StateMessage } from '../../shared/state-message';
import { StatusBadge } from '../../shared/status-badge';
import { DocumentApi } from './document.api';
import { DocumentDetail } from './document.models';
import { ACCEPT_ATTRIBUTE, JOB_LABEL, POLL_MILLIS, SCAN_LABEL, checkFile, documentProblemView, errorCodeText, formatBytes, isInProgress, typeLabel } from './document.text';
import { ProcessingBadge } from './processing-badge';
import { AccessPanel } from '../access/access-panel';

type Phase = 'loading' | 'ready' | 'error';
type Action = 'archive' | 'restore' | 'delete';
type Banner = ProblemView & { traceId: string | null; stale: boolean };

/** One document: current version, all versions, processing history, and the actions upload version, retry, archive and restore. */
@Component({
  selector: 'app-document-detail-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, RouterLink, StateMessage, StatusBadge, ProcessingBadge, AccessPanel],
  templateUrl: './document-detail.page.html',
})
export class DocumentDetailPage {
  private readonly api = inject(DocumentApi);
  private readonly notice = inject(NoticeService);
  private readonly session = inject(SessionService);
  private readonly router = inject(Router);

  readonly documentId = input.required<string>({ alias: 'id' });

  protected readonly accept = ACCEPT_ATTRIBUTE;
  protected readonly typeLabel = typeLabel;
  protected readonly formatBytes = formatBytes;
  protected readonly errorCodeText = errorCodeText;
  protected readonly jobLabel = JOB_LABEL;
  protected readonly scanLabel = SCAN_LABEL;

  protected readonly canManage = computed(() => this.session.has('TENANT_DOC_MANAGE'));
  /** Permanent deletion is for tenant owners only (EPIC-11). */
  protected readonly canDelete = computed(() => this.session.has('TENANT_GOVERNANCE_MANAGE'));
  protected readonly phase = signal<Phase>('loading');
  protected readonly detail = signal<DocumentDetail | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });
  protected readonly canRetry = computed(() => {
    const d = this.detail()?.document;
    return !!d && d.status === 'ACTIVE' && d.currentVersion?.processingStatus === 'FAILED' && d.currentVersion.scanStatus !== 'INFECTED';
  });

  protected readonly working = signal(false);
  protected readonly actionBanner = signal<Banner | null>(null);

  private readonly dialog = viewChild<ElementRef<HTMLDialogElement>>('confirmDialog');
  protected readonly pending = signal<Action | null>(null);
  protected readonly dialogBanner = signal<Banner | null>(null);
  protected readonly submitting = signal(false);

  private sub?: Subscription;
  private pollTimer?: ReturnType<typeof setTimeout>;

  constructor() {
    effect(() => {
      const id = this.documentId();
      untracked(() => this.fetch(id, true));
    });
    inject(DestroyRef).onDestroy(() => {
      this.sub?.unsubscribe();
      clearTimeout(this.pollTimer);
    });
  }

  protected reload(): void {
    this.fetch(this.documentId(), true);
  }

  /** After the access list changed: the document version moved on, so fetch it again without the loading state. */
  protected refresh(): void {
    this.fetch(this.documentId(), false);
  }

  private fetch(id: string, visible: boolean): void {
    this.sub?.unsubscribe();
    clearTimeout(this.pollTimer);
    if (visible) {
      this.phase.set('loading');
      this.problem.set(null);
    }
    this.sub = this.api.get(id).subscribe({
      next: (d) => {
        this.detail.set(d);
        this.phase.set('ready');
        if (isInProgress(d.document.currentVersion?.processingStatus)) {
          this.pollTimer = setTimeout(() => this.fetch(id, false), POLL_MILLIS);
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

  // ---- upload a new version ---------------------------------------------------------------------------------------

  protected onFileChosen(input: HTMLInputElement): void {
    const file = input.files?.[0];
    input.value = '';
    if (!file) return;
    this.actionBanner.set(null);
    const message = checkFile(file);
    if (message) {
      this.actionBanner.set({ kind: 'error', heading: 'This file cannot be uploaded', message, traceId: null, stale: false });
      return;
    }
    this.working.set(true);
    this.api.uploadVersion(this.documentId(), file).subscribe({
      next: () => {
        this.working.set(false);
        this.notice.show('success', 'The new version was uploaded and will be processed shortly.');
        this.fetch(this.documentId(), false);
      },
      error: (e: unknown) => this.failAction(e),
    });
  }

  // ---- retry ------------------------------------------------------------------------------------------------------

  protected retry(): void {
    this.actionBanner.set(null);
    this.working.set(true);
    this.api.retry(this.documentId()).subscribe({
      next: () => {
        this.working.set(false);
        this.notice.show('success', 'Processing was queued again.');
        this.fetch(this.documentId(), false);
      },
      error: (e: unknown) => this.failAction(e),
    });
  }

  private failAction(e: unknown): void {
    this.working.set(false);
    const p = toApiProblem(e);
    this.actionBanner.set({ ...documentProblemView(p), traceId: p.traceId });
  }

  // ---- archive and restore ----------------------------------------------------------------------------------------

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
    const current = this.detail()?.document;
    const action = this.pending();
    if (!current || !action) return;
    this.dialogBanner.set(null);
    this.submitting.set(true);
    if (action === 'delete') {
      this.api.deletePermanently(current.documentId, current.version).subscribe({
        next: () => {
          this.submitting.set(false);
          this.notice.show('success', 'Document deleted permanently.');
          this.dialog()?.nativeElement.close();
          void this.router.navigate(['/knowledge-bases', current.knowledgeBaseId]);
        },
        error: (e: unknown) => {
          this.submitting.set(false);
          const p = toApiProblem(e);
          this.dialogBanner.set({ ...documentProblemView(p), traceId: p.traceId });
        },
      });
      return;
    }
    const call = action === 'archive' ? this.api.archive(current.documentId, current.version) : this.api.restore(current.documentId, current.version);
    call.subscribe({
      next: () => {
        this.submitting.set(false);
        this.notice.show('success', action === 'archive' ? 'Document archived.' : 'Document restored.');
        this.dialog()?.nativeElement.close();
        this.fetch(this.documentId(), false);
      },
      error: (e: unknown) => {
        this.submitting.set(false);
        const p = toApiProblem(e);
        this.dialogBanner.set({ ...documentProblemView(p), traceId: p.traceId });
      },
    });
  }

  /** After a stale-data conflict: close the dialog and reload the document. */
  protected reloadAfterConflict(): void {
    this.dialog()?.nativeElement.close();
    this.reload();
  }
}
