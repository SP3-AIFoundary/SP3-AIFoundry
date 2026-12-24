import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, map, throwError } from 'rxjs';
import { toApiProblem } from '../../core/api/api-problem';
import { API_BASE_URL } from '../../core/config/api-config';
import { Page } from '../knowledge/knowledge.models';
import { DocumentAccess, DepartmentDetail, DepartmentPage, PrincipalRef, SearchBody, SearchResult, TenantMember } from './access.models';

/** HTTP client for departments, document access and the retrieval test. Every error is converted to an ApiProblem. */
@Injectable({ providedIn: 'root' })
export class AccessApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);

  // ---- departments ------------------------------------------------------------------------------------------------

  listDepartments(page: number, size: number, q?: string): Observable<DepartmentPage> {
    let params = new HttpParams().set('page', page).set('size', size);
    if (q?.trim()) params = params.set('q', q.trim());
    return this.http.get<DepartmentPage>(`${this.base}/departments`, { params }).pipe(this.mapError());
  }

  getDepartment(id: string): Observable<DepartmentDetail> {
    return this.http.get<DepartmentDetail>(this.dept(id)).pipe(this.mapError());
  }

  createDepartment(name: string, description: string | null): Observable<DepartmentDetail> {
    return this.http.post<DepartmentDetail>(`${this.base}/departments`, { name, description }).pipe(this.mapError());
  }

  updateDepartment(id: string, version: number, name: string, description: string | null): Observable<DepartmentDetail> {
    return this.http.put<DepartmentDetail>(this.dept(id), { name, description }, { headers: this.ifMatch(version) }).pipe(this.mapError());
  }

  setMembers(id: string, version: number, userIds: string[]): Observable<DepartmentDetail> {
    return this.http.put<DepartmentDetail>(`${this.dept(id)}/members`, { userIds }, { headers: this.ifMatch(version) }).pipe(this.mapError());
  }

  deleteDepartment(id: string, version: number): Observable<void> {
    return this.http.delete<void>(this.dept(id), { headers: this.ifMatch(version) }).pipe(this.mapError());
  }

  /** Members of the tenant, for choosing people (needs TENANT_USER_READ). Deactivated users are not offered. */
  searchMembers(q: string): Observable<Page<TenantMember>> {
    let params = new HttpParams().set('page', 0).set('size', 10);
    if (q.trim()) params = params.set('q', q.trim());
    return this.http
      .get<Page<TenantMember>>(`${this.base}/users`, { params })
      .pipe(
        map((p) => ({ ...p, items: p.items.filter((m) => m.status !== 'DEACTIVATED') })),
        this.mapError(),
      );
  }

  // ---- document access --------------------------------------------------------------------------------------------

  getAccess(documentId: string): Observable<DocumentAccess> {
    return this.http.get<DocumentAccess>(this.access(documentId)).pipe(this.mapError());
  }

  setAccess(documentId: string, version: number, mode: string, principals: PrincipalRef[]): Observable<DocumentAccess> {
    return this.http
      .put<DocumentAccess>(this.access(documentId), { mode, principals }, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  // ---- retrieval --------------------------------------------------------------------------------------------------

  search(body: SearchBody): Observable<SearchResult> {
    return this.http.post<SearchResult>(`${this.base}/retrieval/search`, body).pipe(this.mapError());
  }

  private dept(id: string): string {
    return `${this.base}/departments/${encodeURIComponent(id)}`;
  }

  private access(documentId: string): string {
    return `${this.base}/documents/${encodeURIComponent(documentId)}/access`;
  }

  private ifMatch(version: number): HttpHeaders {
    return new HttpHeaders({ 'If-Match': `"${version}"` });
  }

  private mapError<T>() {
    return catchError<T, Observable<never>>((e: unknown) => throwError(() => toApiProblem(e)));
  }
}

