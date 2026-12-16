import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, throwError } from 'rxjs';
import { toApiProblem } from '../../core/api/api-problem';
import { API_BASE_URL } from '../../core/config/api-config';
import { Page } from '../tenants/tenant.models';
import {
  AccountStatus,
  InvitedPlatformUser,
  InvitedTenantMember,
  PlatformUser,
  TenantMember,
  UserListParams,
} from './identity.models';

/** HTTP client for the platform administrator's identity endpoints. Every error is converted to an ApiProblem. */
@Injectable({ providedIn: 'root' })
export class IdentityAdminApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);

  tenantUsers(tenantId: string, p: UserListParams): Observable<Page<TenantMember>> {
    return this.http
      .get<Page<TenantMember>>(`${this.base}/tenants/${encodeURIComponent(tenantId)}/users`, { params: this.params(p) })
      .pipe(this.mapError());
  }

  inviteOwner(tenantId: string, displayName: string): Observable<InvitedTenantMember> {
    return this.http
      .post<InvitedTenantMember>(`${this.base}/tenants/${encodeURIComponent(tenantId)}/owner-invitation`, { displayName })
      .pipe(this.mapError());
  }

  platformUsers(p: UserListParams): Observable<Page<PlatformUser>> {
    return this.http.get<Page<PlatformUser>>(`${this.base}/platform/users`, { params: this.params(p) }).pipe(this.mapError());
  }

  invitePlatformUser(email: string, displayName: string): Observable<InvitedPlatformUser> {
    return this.http.post<InvitedPlatformUser>(`${this.base}/platform/users`, { email, displayName }).pipe(this.mapError());
  }

  setPlatformUserStatus(userId: string, status: Exclude<AccountStatus, 'INVITED'>): Observable<PlatformUser> {
    return this.http
      .patch<PlatformUser>(`${this.base}/platform/users/${encodeURIComponent(userId)}`, { status })
      .pipe(this.mapError());
  }

  reinvitePlatformUser(userId: string): Observable<InvitedPlatformUser> {
    return this.http
      .post<InvitedPlatformUser>(`${this.base}/platform/users/${encodeURIComponent(userId)}/invitation`, null)
      .pipe(this.mapError());
  }

  private params(p: UserListParams): HttpParams {
    let params = new HttpParams().set('page', p.page).set('size', p.size);
    if (p.status) params = params.set('status', p.status);
    if (p.q?.trim()) params = params.set('q', p.q.trim());
    return params;
  }

  private mapError<T>() {
    return catchError<T, Observable<never>>((e: unknown) => throwError(() => toApiProblem(e)));
  }
}
