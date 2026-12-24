import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, throwError } from 'rxjs';
import { toApiProblem } from '../../core/api/api-problem';
import { API_BASE_URL } from '../../core/config/api-config';
import { Page } from '../knowledge/knowledge.models';
import {
  AssistantAccess,
  AssistantDetail,
  AssistantListParams,
  AssistantSummary,
  ChatModelOption,
  CreateAssistantBody,
  PlaygroundResult,
  PrincipalRef,
  RoleOption,
  UpdateAssistantBody,
  VersionSummary,
  AssistantVersion,
} from './assistant.models';

/** HTTP client for /api/v1/assistants. Every error is converted to an ApiProblem. */
@Injectable({ providedIn: 'root' })
export class AssistantApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);

  private get url(): string {
    return `${this.base}/assistants`;
  }

  private one(id: string): string {
    return `${this.url}/${encodeURIComponent(id)}`;
  }

  list(p: AssistantListParams): Observable<Page<AssistantSummary>> {
    let params = new HttpParams().set('page', p.page).set('size', p.size).set('status', p.status);
    if (p.q?.trim()) params = params.set('q', p.q.trim());
    return this.http.get<Page<AssistantSummary>>(this.url, { params }).pipe(this.mapError());
  }

  get(id: string): Observable<AssistantDetail> {
    return this.http.get<AssistantDetail>(this.one(id)).pipe(this.mapError());
  }

  create(body: CreateAssistantBody): Observable<AssistantDetail> {
    return this.http.post<AssistantDetail>(this.url, body).pipe(this.mapError());
  }

  update(id: string, version: number, body: UpdateAssistantBody): Observable<AssistantDetail> {
    return this.http.put<AssistantDetail>(this.one(id), body, { headers: this.ifMatch(version) }).pipe(this.mapError());
  }

  publish(id: string, version: number): Observable<AssistantDetail> {
    return this.http.post<AssistantDetail>(`${this.one(id)}/publish`, null, { headers: this.ifMatch(version) }).pipe(this.mapError());
  }

  archive(id: string, version: number): Observable<AssistantDetail> {
    return this.http.post<AssistantDetail>(`${this.one(id)}/archive`, null, { headers: this.ifMatch(version) }).pipe(this.mapError());
  }

  restore(id: string, version: number): Observable<AssistantDetail> {
    return this.http.post<AssistantDetail>(`${this.one(id)}/restore`, null, { headers: this.ifMatch(version) }).pipe(this.mapError());
  }

  versions(id: string): Observable<VersionSummary[]> {
    return this.http.get<VersionSummary[]>(`${this.one(id)}/versions`).pipe(this.mapError());
  }

  versionDetail(id: string, number: number): Observable<AssistantVersion> {
    return this.http.get<AssistantVersion>(`${this.one(id)}/versions/${number}`).pipe(this.mapError());
  }

  copyToDraft(id: string, version: number, number: number): Observable<AssistantDetail> {
    return this.http
      .post<AssistantDetail>(`${this.one(id)}/versions/${number}/copy-to-draft`, null, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  getAccess(id: string): Observable<AssistantAccess> {
    return this.http.get<AssistantAccess>(`${this.one(id)}/access`).pipe(this.mapError());
  }

  setAccess(id: string, version: number, mode: string, principals: PrincipalRef[]): Observable<AssistantAccess> {
    return this.http.put<AssistantAccess>(`${this.one(id)}/access`, { mode, principals }, { headers: this.ifMatch(version) }).pipe(this.mapError());
  }

  accessOptions(): Observable<RoleOption[]> {
    return this.http.get<RoleOption[]>(`${this.url}/access-options`).pipe(this.mapError());
  }

  /** {@code source} omitted: the draft when there is one, otherwise the live version. */
  playground(id: string, query: string, source?: 'DRAFT' | 'PUBLISHED'): Observable<PlaygroundResult> {
    return this.http.post<PlaygroundResult>(`${this.one(id)}/playground/search`, source ? { query, source } : { query }).pipe(this.mapError());
  }

  /** The chat models enabled for the caller's tenant. */
  chatModels(): Observable<ChatModelOption[]> {
    return this.http
      .get<ChatModelOption[]>(`${this.base}/models`, { params: new HttpParams().set('purpose', 'CHAT') })
      .pipe(this.mapError());
  }

  private ifMatch(version: number): HttpHeaders {
    return new HttpHeaders({ 'If-Match': `"${version}"` });
  }

  private mapError<T>() {
    return catchError<T, Observable<never>>((e: unknown) => throwError(() => toApiProblem(e)));
  }
}
