import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, throwError } from 'rxjs';
import { toApiProblem } from '../../core/api/api-problem';
import { API_BASE_URL } from '../../core/config/api-config';
import {
  AssignBody,
  CreatePlanBody,
  Plan,
  TenantSubscription,
  UpdatePlanBody,
  UsageBreakdown,
  UsageQuery,
  UsageSummary,
} from './subscription.models';

/** HTTP client for the platform's plan, subscription and usage endpoints. Every error is converted to an ApiProblem. */
@Injectable({ providedIn: 'root' })
export class SubscriptionAdminApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);

  // ---- plans ----
  plans(): Observable<Plan[]> {
    return this.http.get<Plan[]>(`${this.base}/platform/plans`).pipe(this.mapError());
  }

  createPlan(body: CreatePlanBody): Observable<Plan> {
    return this.http.post<Plan>(`${this.base}/platform/plans`, body).pipe(this.mapError());
  }

  updatePlan(id: string, version: number, body: UpdatePlanBody): Observable<Plan> {
    return this.http
      .put<Plan>(`${this.base}/platform/plans/${encodeURIComponent(id)}`, body, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  // ---- a tenant's subscription ----
  tenantSubscription(tenantId: string): Observable<TenantSubscription> {
    return this.http.get<TenantSubscription>(this.subscriptionUrl(tenantId)).pipe(this.mapError());
  }

  /** The version is required once the tenant has a subscription (fallback = false) and left out for the first assignment. */
  assign(tenantId: string, version: number | null, body: AssignBody): Observable<TenantSubscription> {
    const headers = version === null ? undefined : this.ifMatch(version);
    return this.http.put<TenantSubscription>(this.subscriptionUrl(tenantId), body, { headers }).pipe(this.mapError());
  }

  // ---- usage ----
  usageSummary(q: UsageQuery): Observable<UsageSummary> {
    return this.http.get<UsageSummary>(`${this.base}/platform/usage/summary`, { params: this.params(q, false) }).pipe(this.mapError());
  }

  usageBreakdown(q: UsageQuery): Observable<UsageBreakdown> {
    return this.http.get<UsageBreakdown>(`${this.base}/platform/usage/breakdown`, { params: this.params(q, true) }).pipe(this.mapError());
  }

  private params(q: UsageQuery, withBy: boolean): HttpParams {
    let p = new HttpParams();
    if (q.from) p = p.set('from', q.from);
    if (q.to) p = p.set('to', q.to);
    if (q.tenantId) p = p.set('tenantId', q.tenantId);
    if (withBy && q.by) p = p.set('by', q.by);
    return p;
  }

  private subscriptionUrl(tenantId: string): string {
    return `${this.base}/platform/tenants/${encodeURIComponent(tenantId)}/subscription`;
  }

  private ifMatch(version: number): HttpHeaders {
    return new HttpHeaders({ 'If-Match': `"${version}"` });
  }

  private mapError<T>() {
    return catchError<T, Observable<never>>((e: unknown) => throwError(() => toApiProblem(e)));
  }
}
