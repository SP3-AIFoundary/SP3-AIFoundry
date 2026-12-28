import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, ElementRef, computed, effect, inject, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { SessionService } from '../../core/auth/session.service';
import { NoticeService } from '../../shared/notice.service';
import { StateMessage } from '../../shared/state-message';
import { ChatApi } from './chat.api';
import { AvailableAssistant, ChatMessage, ChatResponse, ConversationDetail, ConversationSummary, Rating } from './chat.models';
import {
  MAX_COMMENT_CHARS,
  MAX_QUESTION_CHARS,
  MAX_TITLE_CHARS,
  chatProblemView,
  errorText,
  fieldMessage,
  sourceName,
  sourceWhere,
  statusNote,
} from './chat.text';

export const CONVERSATION_PAGE_SIZE = 50;
type Phase = 'loading' | 'ready' | 'error';

/**
 * Chat with an assistant (EPIC-09). One page for both routes: /chat (a new conversation) and /chat/:id (an existing one). The
 * left side lists the person's own conversations; the right side shows the thread. Everything shown from the server is plain
 * text: answers, titles and source names are never inserted as HTML. Nothing is stored in the browser.
 */
@Component({
  selector: 'app-chat-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, RouterLink, StateMessage],
  templateUrl: './chat.page.html',
})
export class ChatPage {
  private readonly api = inject(ChatApi);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly notice = inject(NoticeService);
  protected readonly session = inject(SessionService);

  protected readonly maxQuestion = MAX_QUESTION_CHARS;
  protected readonly maxComment = MAX_COMMENT_CHARS;
  protected readonly maxTitle = MAX_TITLE_CHARS;
  protected readonly errorText = errorText;
  protected readonly statusNote = statusNote;
  protected readonly sourceName = sourceName;
  protected readonly sourceWhere = sourceWhere;

  // assistants and conversations
  protected readonly assistants = signal<AvailableAssistant[] | null>(null);
  protected readonly assistantsFailed = signal(false);
  protected readonly chosen = signal<string>('');
  protected readonly conversations = signal<ConversationSummary[]>([]);
  protected readonly listTotal = signal(0);
  protected readonly listPhase = signal<Phase>('loading');
  private listPage = 0;

  // the open conversation
  protected readonly activeId = signal<string | null>(null);
  protected readonly detail = signal<ConversationDetail | null>(null);
  protected readonly detailPhase = signal<Phase>('loading');
  protected readonly detailProblem = signal<ApiProblem | null>(null);

  // composing
  protected readonly draft = signal('');
  protected readonly sending = signal(false);
  protected readonly pendingQuestion = signal<string | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly localError = signal<string | null>(null);

  // rename, delete, feedback
  protected readonly renaming = signal(false);
  protected readonly renameText = signal('');
  protected readonly commentFor = signal<string | null>(null);
  protected readonly commentText = signal('');

  private readonly confirmDialog = viewChild<ElementRef<HTMLDialogElement>>('confirmDialog');
  private readonly bottom = viewChild<ElementRef<HTMLElement>>('bottom');

  protected readonly selectable = computed(() => (this.assistants() ?? []).filter((a) => a.ready));
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? chatProblemView(p) : null;
  });
  protected readonly detailView = computed(() => {
    const p = this.detailProblem();
    return p ? chatProblemView(p) : null;
  });
  protected readonly questionError = computed(() => this.localError() ?? fieldMessage(this.problem(), 'question'));
  protected readonly titleError = computed(() => fieldMessage(this.problem(), 'title'));
  protected readonly commentError = computed(() => fieldMessage(this.problem(), 'comment'));
  protected readonly canOpenDocuments = computed(() => this.session.hasAny('TENANT_DOC_READ', 'TENANT_DOC_MANAGE'));
  protected readonly lastMessageId = computed(() => {
    const m = this.detail()?.messages ?? [];
    return m.length === 0 ? null : m[m.length - 1].messageId;
  });
  /** False when the assistant of the open conversation can no longer be used: the history stays readable. */
  protected readonly continuable = computed(() => {
    const d = this.detail();
    const list = this.assistants();
    if (!d || list === null) return true;
    return list.some((a) => a.assistantId === d.assistantId && a.ready);
  });
  protected readonly canCompose = computed(() => {
    if (this.activeId() === null) return this.selectable().length > 0 && this.chosen() !== '';
    return this.detailPhase() === 'ready' && this.continuable();
  });
  protected readonly canSend = computed(() => this.canCompose() && !this.sending() && this.draft().trim().length > 0);
  protected readonly hasMore = computed(() => this.conversations().length < this.listTotal());
  protected readonly liveMessage = computed(() => {
    if (this.sending()) return 'Waiting for the answer';
    if (this.detailPhase() === 'loading' && this.activeId() !== null) return 'Loading the conversation';
    return '';
  });

  private detailSub?: Subscription;
  private listSub?: Subscription;
  private actionSub?: Subscription;

  constructor() {
    this.loadAssistants();
    this.loadList(0);
    this.route.paramMap.pipe(takeUntilDestroyed()).subscribe((m) => {
      const id = m.get('id');
      this.activeId.set(id);
      this.resetTransient();
      if (id) this.loadDetail(id);
      else {
        this.detail.set(null);
        this.detailPhase.set('ready');
      }
    });
    inject(DestroyRef).onDestroy(() => {
      this.detailSub?.unsubscribe();
      this.listSub?.unsubscribe();
      this.actionSub?.unsubscribe();
    });
    effect(() => {
      this.detail();
      this.pendingQuestion();
      const el = this.bottom()?.nativeElement;
      if (el && typeof el.scrollIntoView === 'function') el.scrollIntoView({ block: 'end' });
    });
  }

  // ---- loading -------------------------------------------------------------------------------------------------------

  private loadAssistants(): void {
    this.api.available().subscribe({
      next: (list) => {
        this.assistants.set(list);
        const first = list.find((a) => a.ready);
        if (first && this.chosen() === '') this.chosen.set(first.assistantId);
      },
      error: () => {
        this.assistants.set([]);
        this.assistantsFailed.set(true);
      },
    });
  }

  private loadList(page: number): void {
    this.listSub?.unsubscribe();
    if (page === 0) this.listPhase.set('loading');
    this.listSub = this.api.conversations(page, CONVERSATION_PAGE_SIZE).subscribe({
      next: (p) => {
        this.listPage = page;
        this.conversations.set(page === 0 ? p.items : [...this.conversations(), ...p.items]);
        this.listTotal.set(p.totalElements);
        this.listPhase.set('ready');
      },
      error: () => this.listPhase.set('error'),
    });
  }

  protected reloadList(): void {
    this.loadList(0);
  }

  protected showOlder(): void {
    this.loadList(this.listPage + 1);
  }

  protected loadDetail(id: string): void {
    this.detailSub?.unsubscribe();
    this.detailPhase.set('loading');
    this.detailProblem.set(null);
    this.detailSub = this.api.conversation(id).subscribe({
      next: (d) => {
        this.detail.set(d);
        this.detailPhase.set('ready');
      },
      error: (e: unknown) => {
        this.detail.set(null);
        this.detailProblem.set(toApiProblem(e));
        this.detailPhase.set('error');
      },
    });
  }

  protected reloadDetail(): void {
    const id = this.activeId();
    if (id) this.loadDetail(id);
  }

  private resetTransient(): void {
    this.problem.set(null);
    this.localError.set(null);
    this.renaming.set(false);
    this.commentFor.set(null);
    this.pendingQuestion.set(null);
  }

  // ---- asking --------------------------------------------------------------------------------------------------------

  protected onDraft(value: string): void {
    this.draft.set(value);
    this.localError.set(null);
  }

  protected onKeydown(event: KeyboardEvent): void {
    if (event.key === 'Enter' && (event.ctrlKey || event.metaKey)) {
      event.preventDefault();
      this.send();
    }
  }

  protected send(): void {
    if (!this.canSend()) return;
    const question = this.draft().trim();
    if (question.length > MAX_QUESTION_CHARS) {
      this.localError.set(`The question can have at most ${MAX_QUESTION_CHARS} characters.`);
      return;
    }
    const assistantId = this.detail()?.assistantId ?? this.chosen();
    this.begin(question);
    this.finish(this.api.ask(assistantId, this.activeId(), question), true);
  }

  protected retry(message: ChatMessage): void {
    const id = this.activeId();
    if (!id || this.sending()) return;
    this.begin(null);
    this.finish(this.api.retry(id, message.messageId), false);
  }

  private begin(question: string | null): void {
    this.problem.set(null);
    this.localError.set(null);
    this.sending.set(true);
    this.pendingQuestion.set(question);
  }

  private finish(call: ReturnType<ChatApi['ask']>, clearDraft: boolean): void {
    this.actionSub?.unsubscribe();
    this.actionSub = call.subscribe({
      next: (r: ChatResponse) => {
        this.sending.set(false);
        this.pendingQuestion.set(null);
        if (clearDraft) this.draft.set('');
        this.loadList(0);
        if (r.conversationId !== this.activeId()) void this.router.navigate(['/chat', r.conversationId]);
        else this.loadDetail(r.conversationId);
      },
      error: (e: unknown) => {
        // the typed question stays in the box, so nothing is lost
        this.sending.set(false);
        this.pendingQuestion.set(null);
        this.problem.set(toApiProblem(e));
      },
    });
  }

  protected newChat(): void {
    void this.router.navigate(['/chat']);
  }

  // ---- rename and delete ---------------------------------------------------------------------------------------------

  protected startRename(): void {
    this.problem.set(null);
    this.renameText.set(this.detail()?.title ?? '');
    this.renaming.set(true);
  }

  protected cancelRename(): void {
    this.renaming.set(false);
    this.problem.set(null);
  }

  protected saveRename(): void {
    const d = this.detail();
    const title = this.renameText().trim();
    if (!d || title === '') return;
    this.problem.set(null);
    this.actionSub?.unsubscribe();
    this.actionSub = this.api.rename(d.conversationId, d.version, title).subscribe({
      next: (s) => {
        this.detail.set({ ...d, title: s.title, version: s.version });
        this.conversations.update((list) => list.map((c) => (c.conversationId === s.conversationId ? { ...c, title: s.title, version: s.version } : c)));
        this.renaming.set(false);
      },
      error: (e: unknown) => this.problem.set(toApiProblem(e)),
    });
  }

  protected askDelete(): void {
    this.problem.set(null);
    this.confirmDialog()?.nativeElement.showModal();
  }

  protected cancelDelete(): void {
    this.confirmDialog()?.nativeElement.close();
  }

  protected confirmDelete(): void {
    const id = this.activeId();
    if (!id) return;
    this.actionSub?.unsubscribe();
    this.actionSub = this.api.remove(id).subscribe({
      next: () => {
        this.confirmDialog()?.nativeElement.close();
        this.notice.show('success', 'The conversation was deleted.');
        this.loadList(0);
        void this.router.navigate(['/chat']);
      },
      error: (e: unknown) => {
        this.confirmDialog()?.nativeElement.close();
        this.problem.set(toApiProblem(e));
      },
    });
  }

  // ---- feedback ------------------------------------------------------------------------------------------------------

  protected rate(message: ChatMessage, rating: Rating): void {
    this.problem.set(null);
    if (message.feedback?.rating === rating) {
      this.api.removeFeedback(message.messageId).subscribe({
        next: () => {
          this.setFeedback(message.messageId, null);
          if (this.commentFor() === message.messageId) this.commentFor.set(null);
        },
        error: (e: unknown) => this.problem.set(toApiProblem(e)),
      });
      return;
    }
    this.api.giveFeedback(message.messageId, rating, null).subscribe({
      next: (f) => {
        this.setFeedback(message.messageId, f);
        if (rating === 'DOWN') {
          this.commentText.set('');
          this.commentFor.set(message.messageId);
        } else if (this.commentFor() === message.messageId) {
          this.commentFor.set(null);
        }
      },
      error: (e: unknown) => this.problem.set(toApiProblem(e)),
    });
  }

  protected saveComment(message: ChatMessage): void {
    const rating = message.feedback?.rating;
    if (!rating) return;
    this.problem.set(null);
    this.api.giveFeedback(message.messageId, rating, this.commentText().trim() || null).subscribe({
      next: (f) => {
        this.setFeedback(message.messageId, f);
        this.commentFor.set(null);
      },
      error: (e: unknown) => this.problem.set(toApiProblem(e)),
    });
  }

  private setFeedback(messageId: string, feedback: ChatMessage['feedback']): void {
    const d = this.detail();
    if (!d) return;
    this.detail.set({ ...d, messages: d.messages.map((m) => (m.messageId === messageId ? { ...m, feedback } : m)) });
  }

  protected onChosen(value: string): void {
    this.chosen.set(value);
  }
}
