import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { apiError, buttonByText, installDialogPolyfill, makePage, makeSessionUser, setValue } from '../../../testing/helpers';
import { SessionService } from '../../core/auth/session.service';
import { ChatPage } from './chat.page';
import { chatMatcher } from './chat.matcher';
import { makeAnswer, makeAvailable, makeChatResponse, makeConversation, makeDetail, makeQuestion } from './chat.testing';

async function setup(url = '/chat', permissions = ['TENANT_ASSISTANT_USE', 'TENANT_DOC_READ']) {
  installDialogPolyfill();
  TestBed.configureTestingModule({
    providers: [provideRouter([{ matcher: chatMatcher, component: ChatPage }]), provideHttpClient(), provideHttpClientTesting()],
  });
  TestBed.inject(SessionService).user.set(makeSessionUser({ permissions }));
  const harness = await RouterTestingHarness.create();
  const http = TestBed.inject(HttpTestingController);
  await harness.navigateByUrl(url, ChatPage);
  return { harness, http, el: harness.routeNativeElement as HTMLElement };
}

async function settle(h: RouterTestingHarness): Promise<void> {
  h.detectChanges();
  await h.fixture.whenStable();
  h.detectChanges();
}

const LIST = (r: { url: string }) => r.url === '/api/v1/conversations';

/** Answers the three requests a page makes when it opens. */
function open(http: HttpTestingController, opts: { assistants?: unknown[]; conversations?: unknown[]; detail?: unknown } = {}) {
  http.expectOne('/api/v1/assistants/available').flush(opts.assistants ?? [makeAvailable()]);
  const list = http.expectOne(LIST);
  expect(list.request.params.get('page')).toBe('0');
  expect(list.request.params.get('size')).toBe('50');
  list.flush(makePage((opts.conversations ?? []) as never[]));
  if (opts.detail !== undefined) http.expectOne('/api/v1/conversations/c-1').flush(opts.detail);
}

function type(el: HTMLElement, text: string): void {
  setValue(el.querySelector<HTMLTextAreaElement>('#chat-question')!, text);
}

describe('ChatPage: a new conversation', () => {
  it('lists the conversations, offers only ready assistants and keeps Send off until there is a question', async () => {
    const { harness, http, el } = await setup();
    open(http, {
      assistants: [makeAvailable(), makeAvailable({ assistantId: 'as-2', name: 'Broken one', ready: false })],
      conversations: [makeConversation(), makeConversation({ conversationId: 'c-2', title: 'Second' })],
    });
    await settle(harness);
    expect(el.querySelector('a[href="/chat/c-1"]')?.textContent).toContain('How many days off?');
    expect(el.querySelector('a[href="/chat/c-2"]')?.textContent).toContain('Second');
    const options = Array.from(el.querySelectorAll('#chat-assistant option')).map((o) => o.textContent?.trim());
    expect(options).toEqual(['HR helper']);
    expect(el.textContent).toContain('Answers HR questions.');
    expect(el.textContent).toContain('Only you can see this conversation');
    const send = buttonByText(el, 'Send')!;
    expect(send.disabled).toBe(true);
    type(el, '   ');
    await settle(harness);
    expect(buttonByText(el, 'Send')!.disabled).toBe(true);
    type(el, 'How many days off?');
    await settle(harness);
    expect(buttonByText(el, 'Send')!.disabled).toBe(false);
  });

  it('says so when no assistant is available, and gives no composer', async () => {
    const { harness, http, el } = await setup();
    open(http, { assistants: [] });
    await settle(harness);
    expect(el.textContent).toContain('No assistant available');
    expect(el.querySelector('#chat-question')).toBeNull();
    expect(el.textContent).toContain('You have no conversations yet');
  });

  it('sends the question, shows it while waiting, then opens the new conversation with the answer and its sources', async () => {
    const { harness, http, el } = await setup();
    open(http);
    await settle(harness);
    type(el, '  How many days off?  ');
    await settle(harness);
    buttonByText(el, 'Send')!.click();
    const ask = http.expectOne('/api/v1/assistants/as-1/chat');
    expect(ask.request.body).toEqual({ conversationId: null, question: 'How many days off?' });
    await settle(harness);
    expect(el.textContent).toContain('Looking through your documents');
    expect(el.querySelector('.chat-thread')?.textContent).toContain('How many days off?');
    expect(buttonByText(el, 'Waiting for the answer…')!.disabled).toBe(true);
    ask.flush(makeChatResponse());
    await settle(harness);
    http.expectOne(LIST).flush(makePage([makeConversation()]));
    http.expectOne('/api/v1/conversations/c-1').flush(makeDetail());
    await settle(harness);
    expect(TestBed.inject(Router).url).toBe('/chat/c-1');
    expect(el.textContent).toContain('You have 25 days.');
    expect(el.querySelector('a[href="/documents/d-1"]')?.textContent).toContain('Handbook.pdf');
    expect(el.querySelector('.sources')?.textContent).toContain('page 4, Leave');
    expect((el.querySelector('#chat-question') as HTMLTextAreaElement).value).toBe('');
  });

  it('keeps the typed question and shows the reason when the server refuses it', async () => {
    const { harness, http, el } = await setup();
    open(http);
    await settle(harness);
    type(el, 'Hello?');
    await settle(harness);
    buttonByText(el, 'Send')!.click();
    http.expectOne('/api/v1/assistants/as-1/chat').flush(apiError('ASSISTANT_NOT_READY', 'internal detail'), { status: 409, statusText: 'Conflict' });
    await settle(harness);
    expect(el.textContent).toContain('Assistant cannot answer right now');
    expect(el.textContent).not.toContain('internal detail');
    expect(el.textContent).toContain('trace-123');
    expect((el.querySelector('#chat-question') as HTMLTextAreaElement).value).toBe('Hello?');
    expect(el.querySelector('.chat-thread')).toBeNull();
  });

  it('refuses a question that is too long without calling the server', async () => {
    const { harness, http, el } = await setup();
    open(http);
    await settle(harness);
    // maxlength stops a person typing more, so set the value directly as a paste-and-edit would
    type(el, 'a'.repeat(2001));
    await settle(harness);
    buttonByText(el, 'Send')!.click();
    await settle(harness);
    http.expectNone('/api/v1/assistants/as-1/chat');
    expect(el.textContent).toContain('at most 2000 characters');
  });
});

describe('ChatPage: an existing conversation', () => {
  it('shows the thread, answer notes, and source names as text; a lost source shows the fixed sentence', async () => {
    const { harness, http, el } = await setup('/chat/c-1');
    open(http, {
      conversations: [makeConversation()],
      detail: makeDetail({
        messages: [
          makeQuestion({ content: '<img src=x onerror=alert(1)>' }),
          makeAnswer({
            content: '<b>bold?</b> No, plain text.',
            answerStatus: 'PARTIAL',
            sources: [
              { rank: 1, documentId: 'd-1', documentName: 'Handbook.pdf', accessible: true, documentVersion: 1, pageNumber: null, section: null },
              { rank: 2, documentId: 'd-2', documentName: null, accessible: false, documentVersion: 1, pageNumber: null, section: null },
            ],
          }),
        ],
      }),
    });
    await settle(harness);
    expect(el.querySelector('.chat-thread img')).toBeNull();
    expect(el.querySelector('.chat-thread b')).toBeNull();
    expect(el.textContent).toContain('<b>bold?</b> No, plain text.');
    expect(el.textContent).toContain('Only part of your question is covered');
    const items = Array.from(el.querySelectorAll('.sources li')).map((li) => li.textContent?.trim());
    expect(items).toEqual(['Handbook.pdf', 'A source you can no longer access']);
    expect(el.querySelector('a[href="/documents/d-2"]')).toBeNull();
    expect(el.querySelector('a[href="/chat/c-1"]')?.getAttribute('aria-current')).toBe('page');
  });

  it('shows source names without links when the user may not open documents', async () => {
    const { harness, http, el } = await setup('/chat/c-1', ['TENANT_ASSISTANT_USE']);
    open(http, { conversations: [makeConversation()], detail: makeDetail() });
    await settle(harness);
    expect(el.querySelector('.sources')?.textContent).toContain('Handbook.pdf');
    expect(el.querySelector('a[href="/documents/d-1"]')).toBeNull();
  });

  it('a conversation that is not found gives a plain message and a way to start again', async () => {
    const { harness, http, el } = await setup('/chat/c-1');
    http.expectOne('/api/v1/assistants/available').flush([makeAvailable()]);
    http.expectOne(LIST).flush(makePage([]));
    http.expectOne('/api/v1/conversations/c-1').flush(apiError('CONVERSATION_NOT_FOUND'), { status: 404, statusText: 'Not Found' });
    await settle(harness);
    expect(el.textContent).toContain('Conversation not found');
    expect(buttonByText(el, 'New conversation')).toBeDefined();
    expect(el.querySelector('#chat-question')).toBeNull();
  });

  it('asks a follow-up in the same conversation and reloads it', async () => {
    const { harness, http, el } = await setup('/chat/c-1');
    open(http, { conversations: [makeConversation()], detail: makeDetail() });
    await settle(harness);
    type(el, 'And sick days?');
    await settle(harness);
    buttonByText(el, 'Send')!.click();
    const ask = http.expectOne('/api/v1/assistants/as-1/chat');
    expect(ask.request.body).toEqual({ conversationId: 'c-1', question: 'And sick days?' });
    ask.flush(makeChatResponse());
    http.expectOne(LIST).flush(makePage([makeConversation()]));
    http.expectOne('/api/v1/conversations/c-1').flush(
      makeDetail({ messages: [makeQuestion(), makeAnswer(), makeQuestion({ messageId: 'm-q2', content: 'And sick days?' }), makeAnswer({ messageId: 'm-a2', content: '10 days.' })] }),
    );
    await settle(harness);
    expect(el.querySelectorAll('.msg').length).toBe(4);
    expect(el.textContent).toContain('10 days.');
  });

  it('a failed last answer says why in plain words and can be tried again', async () => {
    const { harness, http, el } = await setup('/chat/c-1');
    open(http, {
      conversations: [makeConversation()],
      detail: makeDetail({ messages: [makeQuestion(), makeAnswer({ status: 'FAILED', answerStatus: 'ERROR', errorCode: 'MODEL_UNAVAILABLE', content: '', sources: [] })] }),
    });
    await settle(harness);
    expect(el.textContent).toContain('The answering service did not respond');
    expect(el.textContent).not.toContain('MODEL_UNAVAILABLE');
    buttonByText(el, 'Try again')!.click();
    const retry = http.expectOne('/api/v1/conversations/c-1/messages/m-a1/retry');
    expect(retry.request.method).toBe('POST');
    retry.flush(makeChatResponse());
    http.expectOne(LIST).flush(makePage([makeConversation()]));
    http.expectOne('/api/v1/conversations/c-1').flush(makeDetail());
    await settle(harness);
    expect(el.textContent).toContain('You have 25 days.');
    expect(buttonByText(el, 'Try again')).toBeUndefined();
  });

  it('does not offer Try again on an older failed answer', async () => {
    const { harness, http, el } = await setup('/chat/c-1');
    open(http, {
      conversations: [makeConversation()],
      detail: makeDetail({
        messages: [
          makeQuestion(),
          makeAnswer({ status: 'FAILED', answerStatus: 'ERROR', errorCode: 'ANSWER_FAILED', content: '', sources: [] }),
          makeQuestion({ messageId: 'm-q2' }),
          makeAnswer({ messageId: 'm-a2' }),
        ],
      }),
    });
    await settle(harness);
    expect(el.textContent).toContain('could not be completed');
    expect(buttonByText(el, 'Try again')).toBeUndefined();
  });

  it('can read but not continue a conversation whose assistant is no longer available', async () => {
    const { harness, http, el } = await setup('/chat/c-1');
    open(http, { assistants: [], conversations: [makeConversation()], detail: makeDetail() });
    await settle(harness);
    expect(el.textContent).toContain('You have 25 days.');
    expect(el.textContent).toContain('not available to you any more');
    expect(el.querySelector('#chat-question')).toBeNull();
  });

  it('rates an answer, adds a comment to a DOWN rating, changes it, and takes it back', async () => {
    const { harness, http, el } = await setup('/chat/c-1');
    open(http, { conversations: [makeConversation()], detail: makeDetail() });
    await settle(harness);
    const group = () => el.querySelector('.feedback')!;
    expect(Array.from(group().querySelectorAll('button')).map((b) => b.getAttribute('aria-pressed'))).toEqual(['false', 'false']);

    buttonByText(el, 'Not helpful')!.click();
    const down = http.expectOne('/api/v1/messages/m-a1/feedback');
    expect(down.request.method).toBe('PUT');
    expect(down.request.body).toEqual({ rating: 'DOWN', comment: null });
    down.flush({ rating: 'DOWN', comment: null, updatedAt: '2026-12-20T11:00:00Z' });
    await settle(harness);
    expect(buttonByText(el, 'Not helpful')!.getAttribute('aria-pressed')).toBe('true');
    setValue(el.querySelector<HTMLTextAreaElement>('#comment-m-a1')!, '  Wrong page  ');
    buttonByText(el, 'Save comment')!.click();
    const comment = http.expectOne('/api/v1/messages/m-a1/feedback');
    expect(comment.request.body).toEqual({ rating: 'DOWN', comment: 'Wrong page' });
    comment.flush({ rating: 'DOWN', comment: 'Wrong page', updatedAt: '2026-12-20T11:01:00Z' });
    await settle(harness);
    expect(el.querySelector('#comment-m-a1')).toBeNull();

    buttonByText(el, 'Helpful')!.click();
    http.expectOne('/api/v1/messages/m-a1/feedback').flush({ rating: 'UP', comment: null, updatedAt: '2026-12-20T11:02:00Z' });
    await settle(harness);
    expect(buttonByText(el, 'Helpful')!.getAttribute('aria-pressed')).toBe('true');
    expect(buttonByText(el, 'Not helpful')!.getAttribute('aria-pressed')).toBe('false');

    buttonByText(el, 'Helpful')!.click();
    const remove = http.expectOne('/api/v1/messages/m-a1/feedback');
    expect(remove.request.method).toBe('DELETE');
    remove.flush(null, { status: 204, statusText: 'No Content' });
    await settle(harness);
    expect(buttonByText(el, 'Helpful')!.getAttribute('aria-pressed')).toBe('false');
  });

  it('renames with the version as If-Match and shows the new title in the list', async () => {
    const { harness, http, el } = await setup('/chat/c-1');
    open(http, { conversations: [makeConversation({ version: 3 })], detail: makeDetail({ version: 3 }) });
    await settle(harness);
    buttonByText(el, 'Rename')!.click();
    await settle(harness);
    setValue(el.querySelector<HTMLInputElement>('#chat-title')!, '  Leave rules ');
    buttonByText(el, 'Save title')!.click();
    const req = http.expectOne('/api/v1/conversations/c-1');
    expect(req.request.method).toBe('PATCH');
    expect(req.request.headers.get('If-Match')).toBe('"3"');
    expect(req.request.body).toEqual({ title: 'Leave rules' });
    req.flush(makeConversation({ title: 'Leave rules', version: 4 }));
    await settle(harness);
    expect(el.querySelector('.chat-head h2')?.textContent).toBe('Leave rules');
    expect(el.querySelector('a[href="/chat/c-1"]')?.textContent).toContain('Leave rules');
    expect(el.querySelector('#chat-title')).toBeNull();
  });

  it('a stale rename says the conversation changed and offers to reload', async () => {
    const { harness, http, el } = await setup('/chat/c-1');
    open(http, { conversations: [makeConversation()], detail: makeDetail() });
    await settle(harness);
    buttonByText(el, 'Rename')!.click();
    await settle(harness);
    setValue(el.querySelector<HTMLInputElement>('#chat-title')!, 'Other');
    buttonByText(el, 'Save title')!.click();
    http.expectOne('/api/v1/conversations/c-1').flush(apiError('CONVERSATION_VERSION_CONFLICT'), { status: 409, statusText: 'Conflict' });
    await settle(harness);
    expect(el.textContent).toContain('Changed elsewhere');
    buttonByText(el, 'Reload conversation')!.click();
    http.expectOne('/api/v1/conversations/c-1').flush(makeDetail({ version: 1 }));
  });

  it('deletes only after a confirmation, then returns to a new conversation', async () => {
    const { harness, http, el } = await setup('/chat/c-1');
    open(http, { conversations: [makeConversation()], detail: makeDetail() });
    await settle(harness);
    buttonByText(el, 'Delete')!.click();
    await settle(harness);
    http.expectNone('/api/v1/conversations/c-1');
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(true);
    buttonByText(el, 'Cancel')!.click();
    expect(el.querySelector('dialog')?.hasAttribute('open')).toBe(false);

    buttonByText(el, 'Delete')!.click();
    buttonByText(el, 'Delete conversation')!.click();
    const del = http.expectOne('/api/v1/conversations/c-1');
    expect(del.request.method).toBe('DELETE');
    del.flush(null, { status: 204, statusText: 'No Content' });
    await settle(harness);
    http.expectOne(LIST).flush(makePage([]));
    await settle(harness);
    expect(TestBed.inject(Router).url).toBe('/chat');
    expect(el.textContent).toContain('Ask an assistant');
  });

  it('loads older conversations on request', async () => {
    const { harness, http, el } = await setup();
    http.expectOne('/api/v1/assistants/available').flush([makeAvailable()]);
    http.expectOne(LIST).flush(makePage([makeConversation()], { totalElements: 2, totalPages: 2 }));
    await settle(harness);
    buttonByText(el, 'Show older conversations')!.click();
    const more = http.expectOne(LIST);
    expect(more.request.params.get('page')).toBe('1');
    more.flush(makePage([makeConversation({ conversationId: 'c-2', title: 'Older one' })], { page: 1, totalElements: 2, totalPages: 2 }));
    await settle(harness);
    expect(el.querySelectorAll('.chat-list li').length).toBe(2);
    expect(buttonByText(el, 'Show older conversations')).toBeUndefined();
  });
});

describe('chatMatcher', () => {
  const seg = (...paths: string[]) => paths.map((path) => ({ path, parameters: {} }) as never);

  it('matches /chat and /chat/:id only', () => {
    expect(chatMatcher(seg('chat'))).not.toBeNull();
    expect(chatMatcher(seg('chat', 'c-1'))?.posParams?.['id'].path).toBe('c-1');
    expect(chatMatcher(seg())).toBeNull();
    expect(chatMatcher(seg('chats'))).toBeNull();
    expect(chatMatcher(seg('chat', 'a', 'b'))).toBeNull();
    expect(chatMatcher(seg('assistants', 'chat'))).toBeNull();
  });
});
