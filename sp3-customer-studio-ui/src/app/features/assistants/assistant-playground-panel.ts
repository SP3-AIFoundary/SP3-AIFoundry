import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, input, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { accessProblemView, scoreText } from '../access/access.text';
import { AssistantApi } from './assistant.api';
import { AssistantDetail, PlaygroundResult } from './assistant.models';
import { assistantProblemView, fieldMessage } from './assistant.text';

export const MAX_PLAYGROUND_CHARS = 2000;
type Source = 'DRAFT' | 'PUBLISHED';

/**
 * Try a question against the saved settings of the draft or the live version. This shows which passages an answer would be
 * based on; no model answers yet. Unsaved edits in the Configuration tab are not used.
 */
@Component({
  selector: 'app-assistant-playground-panel',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterLink],
  templateUrl: './assistant-playground-panel.html',
})
export class AssistantPlaygroundPanel {
  private readonly api = inject(AssistantApi);

  readonly detail = input.required<AssistantDetail>();
  /** True while the Configuration tab has unsaved changes, which this panel does not see. */
  readonly unsaved = input<boolean>(false);

  protected readonly maxChars = MAX_PLAYGROUND_CHARS;
  protected readonly scoreText = scoreText;
  protected readonly choice = signal<Source | null>(null);
  protected readonly source = computed<Source | null>(() => {
    const c = this.choice();
    const d = this.detail();
    if (c === 'DRAFT' && d.draft) return 'DRAFT';
    if (c === 'PUBLISHED' && d.published) return 'PUBLISHED';
    return d.draft ? 'DRAFT' : d.published ? 'PUBLISHED' : null;
  });
  protected readonly both = computed(() => !!this.detail().draft && !!this.detail().published);
  protected readonly query = signal('');
  protected readonly searching = signal(false);
  protected readonly result = signal<PlaygroundResult | null>(null);
  protected readonly asked = signal('');
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    if (!p) return null;
    return p.code.startsWith('ASSISTANT_') || p.code === 'TENANT_NOT_ACTIVE' ? assistantProblemView(p) : accessProblemView(p);
  });
  protected readonly queryError = computed(() => fieldMessage(this.problem(), 'query'));
  protected readonly localError = signal<string | null>(null);
  protected readonly canSearch = computed(() => !this.searching() && this.source() !== null && this.query().trim().length > 0);

  private sub?: Subscription;

  constructor() {
    inject(DestroyRef).onDestroy(() => this.sub?.unsubscribe());
  }

  protected setSource(value: string): void {
    if (value === 'DRAFT' || value === 'PUBLISHED') {
      this.choice.set(value);
      this.result.set(null);
    }
  }

  protected search(): void {
    const source = this.source();
    if (!this.canSearch() || source === null) return;
    const q = this.query().trim();
    if (q.length > MAX_PLAYGROUND_CHARS) {
      this.localError.set(`The question can have at most ${MAX_PLAYGROUND_CHARS} characters.`);
      return;
    }
    this.localError.set(null);
    this.problem.set(null);
    this.result.set(null);
    this.searching.set(true);
    this.sub?.unsubscribe();
    this.sub = this.api.playground(this.detail().summary.assistantId, q, source).subscribe({
      next: (r) => {
        this.searching.set(false);
        this.asked.set(q);
        this.result.set(r);
      },
      error: (e: unknown) => {
        this.searching.set(false);
        this.problem.set(toApiProblem(e));
      },
    });
  }
}
