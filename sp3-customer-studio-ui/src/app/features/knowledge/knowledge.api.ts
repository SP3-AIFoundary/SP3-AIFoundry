import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, throwError } from 'rxjs';
import { toApiProblem } from '../../core/api/api-problem';
import { API_BASE_URL } from '../../core/config/api-config';
import { CreateKbBody, EmbeddingModelOption, EmbeddingStatus, KbListParams, KnowledgeBase, Page, UpdateKbBody } from './knowledge.models';

/** HTTP client for /api/v1/knowledge-bases. Every error is converted to an ApiProblem. */
@Injectable({ providedIn: 'root' })
export class KnowledgeApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);

  private get url(): string {
    return `${this.base}/knowledge-bases`;
  }

  list(p: KbListParams): Observable<Page<KnowledgeBase>> {
    let params = new HttpParams().set('page', p.page).set('size', p.size).set('status', p.status);
    if (p.q?.trim()) params = params.set('q', p.q.trim());
    return this.http.get<Page<KnowledgeBase>>(this.url, { params }).pipe(this.mapError());
  }

  get(id: string): Observable<KnowledgeBase> {
    return this.http.get<KnowledgeBase>(`${this.url}/${encodeURIComponent(id)}`).pipe(this.mapError());
  }

  create(body: CreateKbBody): Observable<KnowledgeBase> {
    return this.http.post<KnowledgeBase>(this.url, body).pipe(this.mapError());
  }

  update(id: string, version: number, body: UpdateKbBody): Observable<KnowledgeBase> {
    return this.http
      .patch<KnowledgeBase>(`${this.url}/${encodeURIComponent(id)}`, body, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  archive(id: string, version: number): Observable<KnowledgeBase> {
    return this.http
      .post<KnowledgeBase>(`${this.url}/${encodeURIComponent(id)}/archive`, null, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  restore(id: string, version: number): Observable<KnowledgeBase> {
    return this.http
      .post<KnowledgeBase>(`${this.url}/${encodeURIComponent(id)}/restore`, null, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  embeddingStatus(id: string): Observable<EmbeddingStatus> {
    return this.http.get<EmbeddingStatus>(`${this.url}/${encodeURIComponent(id)}/embedding`).pipe(this.mapError());
  }

  setEmbeddingModel(id: string, version: number, modelId: string): Observable<EmbeddingStatus> {
    return this.http
      .put<EmbeddingStatus>(`${this.url}/${encodeURIComponent(id)}/embedding-model`, { modelId }, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  /** {@code modelId} omitted keeps the current model. */
  reindex(id: string, version: number, modelId?: string): Observable<EmbeddingStatus> {
    return this.http
      .post<EmbeddingStatus>(`${this.url}/${encodeURIComponent(id)}/reindex`, modelId ? { modelId } : {}, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  /** The embedding models enabled for the caller's tenant (needs TENANT_MODEL_READ). */
  embeddingModels(): Observable<EmbeddingModelOption[]> {
    return this.http
      .get<EmbeddingModelOption[]>(`${this.base}/models`, { params: new HttpParams().set('purpose', 'EMBEDDING') })
      .pipe(this.mapError());
  }

  private ifMatch(version: number): HttpHeaders {
    return new HttpHeaders({ 'If-Match': `"${version}"` });
  }

  private mapError<T>() {
    return catchError<T, Observable<never>>((e: unknown) => throwError(() => toApiProblem(e)));
  }
}
