import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, throwError } from 'rxjs';
import { toApiProblem } from '../../core/api/api-problem';
import { API_BASE_URL } from '../../core/config/api-config';
import { DocListParams, DocumentDetail, DocumentItem, DocumentPage } from './document.models';

/** HTTP client for the document endpoints. Every error is converted to an ApiProblem. */
@Injectable({ providedIn: 'root' })
export class DocumentApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);

  list(kbId: string, p: DocListParams): Observable<DocumentPage> {
    let params = new HttpParams().set('page', p.page).set('size', p.size).set('status', p.status);
    if (p.q?.trim()) params = params.set('q', p.q.trim());
    return this.http.get<DocumentPage>(`${this.base}/knowledge-bases/${encodeURIComponent(kbId)}/documents`, { params }).pipe(this.mapError());
  }

  get(id: string): Observable<DocumentDetail> {
    return this.http.get<DocumentDetail>(this.doc(id)).pipe(this.mapError());
  }

  /** The browser sets the multipart boundary itself, so no Content-Type is given. */
  upload(kbId: string, file: File): Observable<DocumentItem> {
    return this.http
      .post<DocumentItem>(`${this.base}/knowledge-bases/${encodeURIComponent(kbId)}/documents`, this.form(file))
      .pipe(this.mapError());
  }

  uploadVersion(id: string, file: File): Observable<DocumentItem> {
    return this.http.post<DocumentItem>(`${this.doc(id)}/versions`, this.form(file)).pipe(this.mapError());
  }

  retry(id: string): Observable<DocumentItem> {
    return this.http.post<DocumentItem>(`${this.doc(id)}/retry`, null).pipe(this.mapError());
  }

  archive(id: string, version: number): Observable<DocumentItem> {
    return this.http.post<DocumentItem>(`${this.doc(id)}/archive`, null, { headers: this.ifMatch(version) }).pipe(this.mapError());
  }

  restore(id: string, version: number): Observable<DocumentItem> {
    return this.http.post<DocumentItem>(`${this.doc(id)}/restore`, null, { headers: this.ifMatch(version) }).pipe(this.mapError());
  }

  /** Permanent deletion of an archived document (owner only). The answer is empty (204). */
  deletePermanently(id: string, version: number): Observable<void> {
    return this.http.delete<void>(this.doc(id), { headers: this.ifMatch(version) }).pipe(this.mapError());
  }

  private doc(id: string): string {
    return `${this.base}/documents/${encodeURIComponent(id)}`;
  }

  private form(file: File): FormData {
    const form = new FormData();
    form.append('file', file, file.name);
    return form;
  }

  private ifMatch(version: number): HttpHeaders {
    return new HttpHeaders({ 'If-Match': `"${version}"` });
  }

  private mapError<T>() {
    return catchError<T, Observable<never>>((e: unknown) => throwError(() => toApiProblem(e)));
  }
}
