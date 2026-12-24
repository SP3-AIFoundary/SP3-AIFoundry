import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { StateMessage } from '../../shared/state-message';
import { KnowledgeApi } from '../knowledge/knowledge.api';
import { KnowledgeBase } from '../knowledge/knowledge.models';
import { AccessApi } from './access.api';
import { SearchResult } from './access.models';
import { accessProblemView, fieldMessage, scoreText } from './access.text';

type Phase = 'loading' | 'ready' | 'error';

export const MAX_QUERY_CHARS = 2000;
export const MAX_SEARCH_KBS = 10;
const LIMITS: readonly number[] = [3, 5, 8, 12, 20];

/**
 * Try a question against knowledge bases and see which passages come back (EPIC-07). The same access rules apply as for an
 * assistant: the person asking sees only passages from documents they may read, whatever their role.
 */
@Component({
  selector: 'app-retrieval-test-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterLink, StateMessage],
  templateUrl: './retrieval-test.page.html',
})
export class RetrievalTestPage {
  private readonly api = inject(AccessApi);
  private readonly kbApi = inject(KnowledgeApi);

  protected readonly maxChars = MAX_QUERY_CHARS;
  protected readonly maxKbs = MAX_SEARCH_KBS;
  protected readonly limits = LIMITS;
  protected readonly scoreText = scoreText;

  protected readonly phase = signal<Phase>('loading');
  protected readonly loadProblem = signal<ApiProblem | null>(null);
  protected readonly loadView = computed(() => {
    const p = this.loadProblem();
    return p ? describeProblem(p) : null;
  });
  protected readonly kbs = signal<KnowledgeBase[]>([]);

  protected readonly chosen = signal<string[]>([]);
  protected readonly query = signal('');
  protected readonly limit = signal(8);
  protected readonly searching = signal(false);
  protected readonly result = signal<SearchResult | null>(null);
  protected readonly asked = signal('');
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? accessProblemView(p) : null;
  });
  protected readonly queryError = computed(() => fieldMessage(this.problem(), 'query'));
  protected readonly localError = signal<string | null>(null);
  protected readonly canSearch = computed(() => !this.searching() && this.chosen().length > 0 && this.query().trim().length > 0);

  private sub?: Subscription;
  private searchSub?: Subscription;

  constructor() {
    this.load();
    inject(DestroyRef).onDestroy(() => {
      this.sub?.unsubscribe();
      this.searchSub?.unsubscribe();
    });
  }

  protected load(): void {
    this.sub?.unsubscribe();
    this.phase.set('loading');
    this.loadProblem.set(null);
    this.sub = this.kbApi.list({ page: 0, size: 100, status: 'ACTIVE' }).subscribe({
      next: (p) => {
        this.kbs.set(p.items);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.loadProblem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  protected isChosen(id: string): boolean {
    return this.chosen().includes(id);
  }

  protected toggle(id: string, on: boolean): void {
    this.localError.set(null);
    if (!on) {
      this.chosen.update((l) => l.filter((x) => x !== id));
      return;
    }
    if (this.chosen().length >= MAX_SEARCH_KBS) {
      this.localError.set(`At most ${MAX_SEARCH_KBS} knowledge bases can be searched at once.`);
      return;
    }
    this.chosen.update((l) => (l.includes(id) ? l : [...l, id]));
  }

  protected setLimit(value: string): void {
    const n = Number(value);
    if (this.limits.includes(n)) this.limit.set(n);
  }

  protected search(): void {
    if (!this.canSearch()) return;
    const q = this.query().trim();
    if (q.length > MAX_QUERY_CHARS) {
      this.localError.set(`The question can have at most ${MAX_QUERY_CHARS} characters.`);
      return;
    }
    this.localError.set(null);
    this.problem.set(null);
    this.result.set(null);
    this.searching.set(true);
    this.searchSub?.unsubscribe();
    this.searchSub = this.api.search({ knowledgeBaseIds: this.chosen(), query: q, limit: this.limit() }).subscribe({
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

  protected kbName(id: string): string {
    return this.kbs().find((k) => k.knowledgeBaseId === id)?.name ?? 'Knowledge base';
  }
}
