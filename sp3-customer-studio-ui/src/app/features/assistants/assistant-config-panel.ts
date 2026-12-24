import { ChangeDetectionStrategy, Component, computed, effect, inject, input, output, signal, untracked } from '@angular/core';
import { Subscription, forkJoin } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { NoticeService } from '../../shared/notice.service';
import { KnowledgeApi } from '../knowledge/knowledge.api';
import { KnowledgeBase } from '../knowledge/knowledge.models';
import { AssistantApi } from './assistant.api';
import { AssistantDetail, ChatModelOption } from './assistant.models';
import {
  ASSISTANT_LIMITS,
  AssistantForm,
  FormErrors,
  assistantProblemView,
  checkForm,
  fieldMessage,
  formFrom,
  sameForm,
  toBody,
} from './assistant.text';

type Phase = 'loading' | 'ready' | 'error';

interface KbChoice {
  id: string;
  name: string;
  archived: boolean;
}

/** The editable draft: name, instructions, model, knowledge bases and answer settings. Saving never publishes. */
@Component({
  selector: 'app-assistant-config-panel',
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './assistant-config-panel.html',
})
export class AssistantConfigPanel {
  private readonly api = inject(AssistantApi);
  private readonly kbApi = inject(KnowledgeApi);
  private readonly notice = inject(NoticeService);

  readonly detail = input.required<AssistantDetail>();
  readonly editable = input<boolean>(true);
  readonly saved = output<AssistantDetail>();
  readonly dirtyChange = output<boolean>();

  protected readonly limits = ASSISTANT_LIMITS;
  protected readonly phase = signal<Phase>('loading');
  protected readonly loadProblem = signal<ApiProblem | null>(null);
  protected readonly loadView = computed(() => {
    const p = this.loadProblem();
    return p ? describeProblem(p) : null;
  });
  protected readonly kbs = signal<KnowledgeBase[]>([]);
  protected readonly models = signal<ChatModelOption[]>([]);

  protected readonly baseline = signal<AssistantForm>(formFrom(this.emptyDetail()));
  protected readonly form = signal<AssistantForm>(formFrom(this.emptyDetail()));
  protected readonly dirty = computed(() => !sameForm(this.form(), this.baseline()));
  protected readonly localErrors = signal<FormErrors>({});
  protected readonly saving = signal(false);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly banner = computed(() => {
    const p = this.problem();
    if (!p) return null;
    if (p.code === 'VALIDATION_FAILED' && p.details.length > 0) return null;
    return assistantProblemView(p);
  });

  /** Active knowledge bases plus any already chosen one that is archived now, so it can be removed. */
  protected readonly kbChoices = computed<KbChoice[]>(() => {
    const active = this.kbs().map((k) => ({ id: k.knowledgeBaseId, name: k.name, archived: false }));
    const known = new Set(active.map((k) => k.id));
    const d = this.detail();
    const extra = [...(d.draft?.knowledgeBases ?? []), ...(d.published?.knowledgeBases ?? [])]
      .filter((k) => this.form().knowledgeBaseIds.includes(k.knowledgeBaseId) && !known.has(k.knowledgeBaseId))
      .map((k) => ({ id: k.knowledgeBaseId, name: k.name, archived: true }));
    const seen = new Set<string>();
    return [...active, ...extra].filter((k) => (seen.has(k.id) ? false : (seen.add(k.id), true)));
  });
  /** The chosen model may have been disabled since; it is still listed so the person sees what is wrong. */
  protected readonly modelChoices = computed(() => {
    const list = this.models();
    const id = this.form().modelId;
    if (!id || list.some((m) => m.modelId === id)) return list.map((m) => ({ id: m.modelId, label: `${m.displayName} (${m.provider})`, gone: false }));
    const v = this.detail().draft?.model ?? this.detail().published?.model;
    return [
      ...list.map((m) => ({ id: m.modelId, label: `${m.displayName} (${m.provider})`, gone: false })),
      { id, label: `${v?.displayName ?? 'Chosen model'} (not available)`, gone: true },
    ];
  });
  protected readonly nameError = computed(() => this.localErrors().name ?? fieldMessage(this.problem(), 'name'));
  protected readonly counts = computed(() => ({
    instructions: this.form().instructions.length,
    description: this.form().description.length,
  }));

  private lastKey = '';
  private loadSub?: Subscription;

  constructor() {
    effect(() => {
      const d = this.detail();
      const key = `${d.summary.assistantId}:${d.summary.version}:${d.draft?.updatedAt ?? ''}:${d.published?.versionId ?? ''}`;
      untracked(() => {
        if (key === this.lastKey) return;
        this.lastKey = key;
        const f = formFrom(d);
        this.baseline.set(f);
        this.form.set(f);
        this.localErrors.set({});
        this.problem.set(null);
        this.dirtyChange.emit(false);
      });
    });
    this.loadLists();
  }

  protected loadLists(): void {
    this.loadSub?.unsubscribe();
    this.phase.set('loading');
    this.loadProblem.set(null);
    this.loadSub = forkJoin({
      kbs: this.kbApi.list({ page: 0, size: 100, status: 'ACTIVE' }),
      models: this.api.chatModels(),
    }).subscribe({
      next: (r) => {
        this.kbs.set(r.kbs.items);
        this.models.set(r.models);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.loadProblem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  protected set<K extends keyof AssistantForm>(key: K, value: AssistantForm[K]): void {
    this.form.update((f) => ({ ...f, [key]: value }));
    this.localErrors.update((e) => ({ ...e, [key]: undefined }));
    this.dirtyChange.emit(this.dirty());
  }

  protected isChosen(id: string): boolean {
    return this.form().knowledgeBaseIds.includes(id);
  }

  protected toggleKb(id: string, on: boolean): void {
    const current = this.form().knowledgeBaseIds;
    if (!on) {
      this.set('knowledgeBaseIds', current.filter((x) => x !== id));
    } else if (!current.includes(id)) {
      this.set('knowledgeBaseIds', [...current, id]);
    }
  }

  protected discard(): void {
    this.form.set(this.baseline());
    this.localErrors.set({});
    this.problem.set(null);
    this.dirtyChange.emit(false);
  }

  protected save(): void {
    if (this.saving() || !this.editable()) return;
    const errors = checkForm(this.form());
    this.localErrors.set(errors);
    this.problem.set(null);
    if (Object.values(errors).some(Boolean)) return;
    const d = this.detail();
    this.saving.set(true);
    this.api.update(d.summary.assistantId, d.summary.version, toBody(this.form())).subscribe({
      next: (updated) => {
        this.saving.set(false);
        this.notice.show('success', 'Draft saved. It is not live until you publish it.');
        this.saved.emit(updated);
      },
      error: (e: unknown) => {
        this.saving.set(false);
        this.problem.set(toApiProblem(e));
      },
    });
  }

  protected fieldError(field: keyof AssistantForm): string | null {
    return this.localErrors()[field] ?? fieldMessage(this.problem(), field);
  }

  private emptyDetail(): AssistantDetail {
    return {
      summary: {
        assistantId: '',
        name: '',
        description: null,
        status: 'DRAFT',
        accessMode: 'ALL',
        currentVersionNumber: null,
        hasDraft: false,
        needsAttention: false,
        createdAt: '',
        updatedAt: '',
        archivedAt: null,
        version: 0,
      },
      published: null,
      draft: null,
      draftIssues: [],
      publishedIssues: [],
    };
  }
}
