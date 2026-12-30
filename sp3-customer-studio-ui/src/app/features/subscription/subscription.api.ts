import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, throwError } from 'rxjs';
import { toApiProblem } from '../../core/api/api-problem';
import { API_BASE_URL } from '../../core/config/api-config';
import { MyUsage, SubscriptionView, UsageBreakdown, UsageQuery, UsageSummary } from './subscription.models';

/** HTTP client for the tenant's own plan and usage. Every error is converted to an ApiProblem. */
@Injectable({ providedIn: 'root' })
export class SubscriptionApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);

  subscription(): Observable<SubscriptionView> {
    return this.http.get<SubscriptionView>(`${this.base}/subscription`).pipe(this.mapError());
  }

  usageSummary(q: UsageQuery): Observable<UsageSummary> {
    return this.http.get<UsageSummary>(`${this.base}/usage/summary`, { params: this.params(q, false) }).pipe(this.mapError());
  }

  usageBreakdown(q: UsageQuery): Observable<UsageBreakdown> {
    return this.http.get<UsageBreakdown>(`${this.base}/usage/breakdown`, { params: this.params(q, true) }).pipe(this.mapError());
  }

  myUsage(q: UsageQuery): Observable<MyUsage> {
    return this.http.get<MyUsage>(`${this.base}/usage/me`, { params: this.params(q, false) }).pipe(this.mapError());
  }

  private params(q: UsageQuery, withBy: boolean): HttpParams {
    let p = new HttpParams();
    if (q.from) p = p.set('from', q.from);
    if (q.to) p = p.set('to', q.to);
    if (withBy && q.by) p = p.set('by', q.by);
    return p;
  }

  private mapError<T>() {
    return catchError<T, Observable<never>>((e: unknown) => throwError(() => toApiProblem(e)));
  }
}
