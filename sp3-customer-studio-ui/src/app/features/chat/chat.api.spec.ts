import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError, makePage } from '../../../testing/helpers';
import { ApiProblem } from '../../core/api/api-problem';
import { ChatApi } from './chat.api';
import { makeAvailable, makeChatResponse, makeConversation, makeDetail } from './chat.testing';

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  return { api: TestBed.inject(ChatApi), http: TestBed.inject(HttpTestingController) };
}

describe('ChatApi', () => {
  it('lists the assistants the user may use', () => {
    const { api, http } = setup();
    api.available().subscribe();
    const req = http.expectOne('/api/v1/assistants/available');
    expect(req.request.method).toBe('GET');
    req.flush([makeAvailable()]);
  });

  it('asks with the assistant in the path, a null conversation for a new one, and nothing else', () => {
    const { api, http } = setup();
    api.ask('as 1', null, 'Hello?').subscribe();
    const req = http.expectOne('/api/v1/assistants/as%201/chat');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ conversationId: null, question: 'Hello?' });
    expect(req.request.headers.has('If-Match')).toBe(false);
    req.flush(makeChatResponse());
  });

  it('continues a conversation and retries an answer', () => {
    const { api, http } = setup();
    api.ask('as-1', 'c-1', 'More?').subscribe();
    expect(http.expectOne('/api/v1/assistants/as-1/chat').request.body).toEqual({ conversationId: 'c-1', question: 'More?' });
    api.retry('c-1', 'm-a1').subscribe();
    const retry = http.expectOne('/api/v1/conversations/c-1/messages/m-a1/retry');
    expect(retry.request.method).toBe('POST');
    expect(retry.request.body).toBeNull();
  });

  it('lists conversations with paging and reads one', () => {
    const { api, http } = setup();
    api.conversations(2, 50).subscribe();
    const list = http.expectOne((r) => r.url === '/api/v1/conversations');
    expect(list.request.params.get('page')).toBe('2');
    expect(list.request.params.get('size')).toBe('50');
    list.flush(makePage([makeConversation()]));
    api.conversation('c-1').subscribe();
    http.expectOne('/api/v1/conversations/c-1').flush(makeDetail());
  });

  it('renames with If-Match from the version, and deletes', () => {
    const { api, http } = setup();
    api.rename('c-1', 4, 'New title').subscribe();
    const rename = http.expectOne('/api/v1/conversations/c-1');
    expect(rename.request.method).toBe('PATCH');
    expect(rename.request.headers.get('If-Match')).toBe('"4"');
    expect(rename.request.body).toEqual({ title: 'New title' });
    rename.flush(makeConversation({ title: 'New title', version: 5 }));
    api.remove('c-1').subscribe();
    const del = http.expectOne('/api/v1/conversations/c-1');
    expect(del.request.method).toBe('DELETE');
    del.flush(null, { status: 204, statusText: 'No Content' });
  });

  it('gives and removes feedback', () => {
    const { api, http } = setup();
    api.giveFeedback('m-a1', 'DOWN', 'Wrong page').subscribe();
    const put = http.expectOne('/api/v1/messages/m-a1/feedback');
    expect(put.request.method).toBe('PUT');
    expect(put.request.body).toEqual({ rating: 'DOWN', comment: 'Wrong page' });
    put.flush({ rating: 'DOWN', comment: 'Wrong page', updatedAt: '2026-12-20T10:00:00Z' });
    api.removeFeedback('m-a1').subscribe();
    const del = http.expectOne('/api/v1/messages/m-a1/feedback');
    expect(del.request.method).toBe('DELETE');
    del.flush(null, { status: 204, statusText: 'No Content' });
  });

  it('turns every error into an ApiProblem and never puts a question or an id in a query string', () => {
    const { api, http } = setup();
    let problem: unknown;
    api.ask('as-1', null, 'secret question').subscribe({ error: (e) => (problem = e) });
    const req = http.expectOne('/api/v1/assistants/as-1/chat');
    expect(req.request.urlWithParams).not.toContain('secret');
    req.flush(apiError('ASSISTANT_NOT_FOUND', 'The assistant was not found.'), { status: 404, statusText: 'Not Found' });
    expect(problem).toBeInstanceOf(ApiProblem);
    expect((problem as ApiProblem).code).toBe('ASSISTANT_NOT_FOUND');
  });
});
