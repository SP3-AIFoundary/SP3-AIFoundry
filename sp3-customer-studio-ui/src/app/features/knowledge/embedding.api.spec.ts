import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { apiError } from '../../../testing/helpers';
import { ApiProblem } from '../../core/api/api-problem';
import { embeddingProblemView } from './knowledge.text';
import { KnowledgeApi } from './knowledge.api';

function setup() {
  TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
  return { api: TestBed.inject(KnowledgeApi), http: TestBed.inject(HttpTestingController) };
}

const problem = (code: string): ApiProblem => new ApiProblem(409, code, 'm', 't', []);

describe('KnowledgeApi embedding calls', () => {
  it('reads the status', () => {
    const { api, http } = setup();
    api.embeddingStatus('kb 1').subscribe();
    const req = http.expectOne('/api/v1/knowledge-bases/kb%201/embedding');
    expect(req.request.method).toBe('GET');
    req.flush({});
  });

  it('sets the model with the version as If-Match', () => {
    const { api, http } = setup();
    api.setEmbeddingModel('kb-1', 7, 'm-1').subscribe();
    const req = http.expectOne('/api/v1/knowledge-bases/kb-1/embedding-model');
    expect(req.request.method).toBe('PUT');
    expect(req.request.headers.get('If-Match')).toBe('"7"');
    expect(req.request.body).toEqual({ modelId: 'm-1' });
    req.flush({});
  });

  it('re-indexes with or without a model', () => {
    const { api, http } = setup();
    api.reindex('kb-1', 2).subscribe();
    const a = http.expectOne('/api/v1/knowledge-bases/kb-1/reindex');
    expect(a.request.body).toEqual({});
    expect(a.request.headers.get('If-Match')).toBe('"2"');
    a.flush({});
    api.reindex('kb-1', 3, 'm-9').subscribe();
    const b = http.expectOne('/api/v1/knowledge-bases/kb-1/reindex');
    expect(b.request.body).toEqual({ modelId: 'm-9' });
    b.flush({});
  });

  it('lists the embedding models of the tenant', () => {
    const { api, http } = setup();
    api.embeddingModels().subscribe();
    const req = http.expectOne((r) => r.url === '/api/v1/models');
    expect(req.request.params.get('purpose')).toBe('EMBEDDING');
    req.flush([]);
  });

  it('turns errors into problems', () => {
    const { api, http } = setup();
    let seen: ApiProblem | undefined;
    api.embeddingStatus('kb-1').subscribe({ error: (e: ApiProblem) => (seen = e) });
    http.expectOne('/api/v1/knowledge-bases/kb-1/embedding').flush(apiError('KB_NOT_FOUND'), { status: 404, statusText: 'Not Found' });
    expect(seen?.code).toBe('KB_NOT_FOUND');
  });
});

describe('embeddingProblemView', () => {
  it('has its own wording for the embedding codes and falls back for the others', () => {
    expect(embeddingProblemView(problem('EMBEDDING_MODEL_LOCKED')).message).toContain('Re-index');
    expect(embeddingProblemView(problem('EMBEDDING_MODEL_LOCKED')).stale).toBe(true);
    expect(embeddingProblemView(problem('EMBEDDING_MODEL_REQUIRED')).heading).toBe('Choose a model');
    expect(embeddingProblemView(problem('KB_ARCHIVED')).stale).toBe(true);
  });
});
