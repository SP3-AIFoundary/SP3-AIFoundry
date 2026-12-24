import { ChangeDetectionStrategy, Component, DestroyRef, ElementRef, computed, effect, inject, input, output, signal, untracked, viewChild } from '@angular/core';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { ProblemView, describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { NoticeService } from '../../shared/notice.service';
import { POLL_MILLIS } from '../documents/document.text';
import { KnowledgeApi } from './knowledge.api';
import { EmbeddingModelOption, EmbeddingStatus } from './knowledge.models';
import { SUPPORTED_DIMENSIONS, embeddingProblemView } from './knowledge.text';

type Phase = 'loading' | 'ready' | 'error';
type Banner = ProblemView & { traceId: string | null; stale: boolean };

/**
 * Which embedding model a knowledge base uses and how far indexing is (EPIC-06). Owners and admins choose the model while no
 * document is indexed, and re-index to change it afterwards. Refreshes itself while documents are waiting to be indexed.
 */
@Component({
  selector: 'app-embedding-panel',
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './embedding-panel.html',
})
export class EmbeddingPanel {
  private readonly api = inject(KnowledgeApi);
  private readonly notice = inject(NoticeService);
  private readonly session = inject(SessionService);

  readonly kbId = input.required<string>();
  /** Choosing and re-indexing are only offered while the knowledge base is active. */
  readonly kbActive = input<boolean>(true);

  /** True while documents of this base are waiting for, or being given, their embeddings. */
  readonly indexing = output<boolean>();
  /** The knowledge base version after a change, so the page keeps its If-Match value current. */
  readonly versionChange = output<number>();

  protected readonly supported = SUPPORTED_DIMENSIONS;
  protected readonly canManage = computed(() => this.session.has('TENANT_KB_MANAGE') && this.kbActive());
  protected readonly canListModels = computed(() => this.canManage() && this.session.has('TENANT_MODEL_READ'));

  protected readonly phase = signal<Phase>('loading');
  protected readonly status = signal<EmbeddingStatus | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly models = signal<EmbeddingModelOption[]>([]);
  protected readonly modelsLoaded = signal(false);
  protected readonly modelsFailed = signal(false);
  protected readonly selected = signal('');
  protected readonly working = signal(false);
  protected readonly banner = signal<Banner | null>(null);
  protected readonly dialogBanner = signal<Banner | null>(null);
  protected readonly dialogModel = signal('');
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });

  /** Models of the supported size; other sizes cannot be used. */
  protected readonly usable = computed(() => this.models().filter((m) => m.embeddingDimensions === SUPPORTED_DIMENSIONS));
  /** Enabled embedding models that cannot be used because their vector size is not the supported one. */
  protected readonly unusable = computed(() => this.models().filter((m) => m.embeddingDimensions !== SUPPORTED_DIMENSIONS));
  protected readonly hasIndexed = computed(() => (this.status()?.documentsIndexed ?? 0) > 0);
  /** Choosing is free until a document is indexed; after that the model changes through re-indexing. */
  protected readonly canChoose = computed(() => this.canManage() && !this.hasIndexed());
  protected readonly changed = computed(() => {
    const s = this.status();
    return this.selected() !== '' && this.selected() !== (s?.embeddingModel?.modelId ?? '');
  });

  private readonly dialog = viewChild<ElementRef<HTMLDialogElement>>('reindexDialog');
  private sub?: Subscription;
  private pollTimer?: ReturnType<typeof setTimeout>;
  private lastIndexing: boolean | null = null;

  constructor() {
    effect(() => {
      this.kbId();
      untracked(() => {
        this.load(true);
        this.loadModels();
      });
    });
    inject(DestroyRef).onDestroy(() => {
      this.sub?.unsubscribe();
      clearTimeout(this.pollTimer);
    });
  }

  protected reload(): void {
    this.load(true);
  }

  private load(visible: boolean): void {
    this.sub?.unsubscribe();
    clearTimeout(this.pollTimer);
    if (visible) {
      this.phase.set('loading');
      this.problem.set(null);
    }
    this.sub = this.api.embeddingStatus(this.kbId()).subscribe({
      next: (s) => this.apply(s),
      error: (e: unknown) => {
        if (visible || this.phase() !== 'ready') {
          this.problem.set(toApiProblem(e));
          this.phase.set('error');
        }
      },
    });
  }

  private loadModels(): void {
    if (!this.canListModels()) return;
    this.api.embeddingModels().subscribe({
      next: (list) => {
        this.models.set(list);
        this.modelsLoaded.set(true);
        this.preselect();
      },
      error: () => {
        this.modelsFailed.set(true);
        this.modelsLoaded.set(true);
      },
    });
  }

  private preselect(): void {
    const current = this.status()?.embeddingModel?.modelId;
    if (current && this.usable().some((m) => m.modelId === current)) {
      this.selected.set(current);
    } else if (!this.selected()) {
      this.selected.set('');
    }
  }

  private apply(s: EmbeddingStatus): void {
    this.status.set(s);
    this.problem.set(null);
    this.phase.set('ready');
    this.preselect();
    const active = s.modelChosen && !s.modelUnavailable && s.documentsWaiting + s.documentsProcessing > 0;
    if (active !== this.lastIndexing) {
      this.lastIndexing = active;
      this.indexing.emit(active);
    }
    if (active) {
      this.pollTimer = setTimeout(() => this.load(false), POLL_MILLIS);
    }
  }

  protected onSelect(value: string): void {
    this.selected.set(value);
  }

  protected save(): void {
    const s = this.status();
    if (!s || !this.selected()) return;
    this.banner.set(null);
    this.working.set(true);
    this.api.setEmbeddingModel(this.kbId(), s.version, this.selected()).subscribe({
      next: (updated) => {
        this.working.set(false);
        this.apply(updated);
        this.versionChange.emit(updated.version);
        this.notice.show('success', 'Embedding model saved. Documents that are ready will be indexed now.');
      },
      error: (e: unknown) => this.fail(e, this.banner),
    });
  }

  protected openReindex(): void {
    this.dialogBanner.set(null);
    this.dialogModel.set(this.status()?.embeddingModel?.modelId ?? '');
    this.dialog()?.nativeElement.showModal();
  }

  protected cancelReindex(): void {
    this.dialog()?.nativeElement.close();
  }

  protected onDialogModel(value: string): void {
    this.dialogModel.set(value);
  }

  protected confirmReindex(): void {
    const s = this.status();
    if (!s) return;
    this.dialogBanner.set(null);
    this.working.set(true);
    const current = s.embeddingModel?.modelId;
    const chosen = this.dialogModel();
    this.api.reindex(this.kbId(), s.version, chosen && chosen !== current ? chosen : undefined).subscribe({
      next: (updated) => {
        this.working.set(false);
        this.apply(updated);
        this.versionChange.emit(updated.version);
        this.notice.show('success', 'Re-indexing started. Documents are indexed again in the background.');
        this.dialog()?.nativeElement.close();
      },
      error: (e: unknown) => this.fail(e, this.dialogBanner),
    });
  }

  /** After a stale-data conflict: close the dialog and fetch the current state. */
  protected reloadAfterConflict(): void {
    this.dialog()?.nativeElement.close();
    this.banner.set(null);
    this.load(true);
  }

  private fail(e: unknown, target: { set(b: Banner | null): void }): void {
    this.working.set(false);
    const p = toApiProblem(e);
    target.set({ ...embeddingProblemView(p), traceId: p.traceId });
  }
}
