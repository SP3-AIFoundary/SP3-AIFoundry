import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, throwError } from 'rxjs';
import { toApiProblem } from '../../core/api/api-problem';
import { API_BASE_URL } from '../../core/config/api-config';
import {
  ChangeStatusBody,
  CreateTenantBody,
  Page,
  Tenant,
  TenantListParams,
  UpdateTenantBody,
} from './tenant.models';

/** Start of a local calendar day as an ISO-8601 instant, e.g. 2026-12-01 -> 2026-11-30T18:30:00.000Z (IST). */
export function startOfLocalDayIso(date: string): string {
  return new Date(`${date}T00:00:00`).toISOString();
}

/** End of a local calendar day as an ISO-8601 instant. */
export function endOfLocalDayIso(date: string): string {
  return new Date(`${date}T23:59:59.999`).toISOString();
}

/** HTTP client for /api/v1/tenants. Every error is converted to an ApiProblem. */
@Injectable({ providedIn: 'root' })
export class TenantApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);

  private get url(): string {
    return `${this.base}/tenants`;
  }

  list(p: TenantListParams): Observable<Page<Tenant>> {
    let params = new HttpParams().set('page', p.page).set('size', p.size).set('sort', p.sort);
    if (p.status) params = params.set('status', p.status);
    if (p.q?.trim()) params = params.set('q', p.q.trim());
    if (p.createdFrom) params = params.set('createdFrom', startOfLocalDayIso(p.createdFrom));
    if (p.createdTo) params = params.set('createdTo', endOfLocalDayIso(p.createdTo));
    return this.http.get<Page<Tenant>>(this.url, { params }).pipe(this.mapError());
  }

  get(id: string): Observable<Tenant> {
    return this.http.get<Tenant>(`${this.url}/${encodeURIComponent(id)}`).pipe(this.mapError());
  }

  create(body: CreateTenantBody): Observable<Tenant> {
    return this.http.post<Tenant>(this.url, body).pipe(this.mapError());
  }

  update(id: string, version: number, body: UpdateTenantBody): Observable<Tenant> {
    return this.http
      .patch<Tenant>(`${this.url}/${encodeURIComponent(id)}`, body, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  changeStatus(id: string, version: number, body: ChangeStatusBody): Observable<Tenant> {
    return this.http
      .patch<Tenant>(`${this.url}/${encodeURIComponent(id)}/status`, body, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  private ifMatch(version: number): HttpHeaders {
    return new HttpHeaders({ 'If-Match': `"${version}"` });
  }

  private mapError<T>() {
    return catchError<T, Observable<never>>((e: unknown) => throwError(() => toApiProblem(e)));
  }
}
