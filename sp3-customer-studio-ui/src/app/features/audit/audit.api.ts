import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, map, throwError } from 'rxjs';
import { toApiProblem } from '../../core/api/api-problem';
import { API_BASE_URL } from '../../core/config/api-config';
import { AuditPage, AuditQuery, LegalHoldBody, LegalHoldView, RetentionBody, RetentionView } from './audit.models';

/** HTTP client for the tenant's audit trail, retention periods and legal hold. Every error is converted to an ApiProblem. */
@Injectable({ providedIn: 'root' })
export class AuditApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);

  actions(): Observable<string[]> {
    return this.http.get<{ actions: string[] }>(`${this.base}/audit-logs/actions`).pipe(
      map((r) => r.actions),
      this.mapError(),
    );
  }

  list(q: AuditQuery, cursor: string | null, limit = 50): Observable<AuditPage> {
    let params = this.params(q).set('limit', String(limit));
    if (cursor) params = params.set('cursor', cursor);
    return this.http.get<AuditPage>(`${this.base}/audit-logs`, { params }).pipe(this.mapError());
  }

  /** The CSV as a file. At most 10 000 rows; the answer says whether more matched. */
  exportCsv(q: AuditQuery): Observable<{ blob: Blob; rows: number; truncated: boolean }> {
    return this.http.get(`${this.base}/audit-logs/export`, { params: this.params(q), responseType: 'blob', observe: 'response' }).pipe(
      map((r) => ({
        blob: r.body ?? new Blob([]),
        rows: Number(r.headers.get('X-Export-Rows') ?? '0'),
        truncated: r.headers.get('X-Export-Truncated') === 'true',
      })),
      this.mapError(),
    );
  }

  retention(): Observable<RetentionView> {
    return this.http.get<RetentionView>(`${this.base}/governance/retention`).pipe(this.mapError());
  }

  /** Version 0 stands for "never set"; the server accepts it for the first set. */
  setRetention(version: number, body: RetentionBody): Observable<RetentionView> {
    return this.http.put<RetentionView>(`${this.base}/governance/retention`, body, { headers: this.ifMatch(version) }).pipe(this.mapError());
  }

  legalHold(): Observable<LegalHoldView> {
    return this.http.get<LegalHoldView>(`${this.base}/governance/legal-hold`).pipe(this.mapError());
  }

  setLegalHold(version: number, body: LegalHoldBody): Observable<LegalHoldView> {
    return this.http.put<LegalHoldView>(`${this.base}/governance/legal-hold`, body, { headers: this.ifMatch(version) }).pipe(this.mapError());
  }

  private params(q: AuditQuery): HttpParams {
    let p = new HttpParams();
    for (const [key, value] of Object.entries(q)) {
      if (typeof value === 'string' && value.trim() !== '') p = p.set(key, value.trim());
    }
    return p;
  }

  private ifMatch(version: number): HttpHeaders {
    return new HttpHeaders({ 'If-Match': `"${version}"` });
  }

  private mapError<T>() {
    return catchError<T, Observable<never>>((e: unknown) => throwError(() => toApiProblem(e)));
  }
}
