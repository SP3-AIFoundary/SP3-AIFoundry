import { HttpClient } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { Observable, catchError, defer, finalize, map, of, shareReplay, switchMap, tap, throwError } from 'rxjs';
import { ApiProblem, toApiProblem } from '../api/api-problem';
import { API_BASE_URL } from '../config/api-config';
import { NoticeService } from '../../shared/notice.service';
import { LoginResponse, SessionUser } from './auth.models';
import { CSRF_HEADERS } from './auth-urls';
import { AuthTokenProvider } from './auth-token.provider';
import { safeReturnUrl } from './return-url';

/** Refresh slightly early so a request never leaves with a token that expires in flight. */
const EXPIRY_SKEW_MS = 30_000;

/**
 * The signed-in session of the customer studio (EPIC-02, reused for EPIC-04).
 *
 * The access token lives only in this object's memory: never in localStorage, sessionStorage, a cookie the script can
 * read, the URL or a log. The refresh token is an HttpOnly cookie the script cannot see. A page reload therefore starts
 * with no token and restores the session through the refresh cookie ({@link ensureRestored}).
 * Everything the UI knows about permissions is for display only; the server authorises every request itself.
 */
@Injectable({ providedIn: 'root' })
export class SessionService implements AuthTokenProvider {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);
  private readonly router = inject(Router);
  private readonly notice = inject(NoticeService);

  private token: string | null = null;
  private tokenExpiresAt = 0;
  private restoring$: Observable<boolean> | null = null;
  private refreshing$: Observable<string> | null = null;

  readonly user = signal<SessionUser | null>(null);
  /** False until the first attempt to restore a session from the refresh cookie has finished. */
  readonly restored = signal(false);

  has(permission: string): boolean {
    return this.user()?.permissions.includes(permission) ?? false;
  }

  hasAny(...permissions: string[]): boolean {
    return permissions.some((p) => this.has(p));
  }

  /** Resolves to true when a tenant-user session exists (restoring it from the refresh cookie on the first call). */
  ensureRestored(): Observable<boolean> {
    if (this.restored()) {
      return of(this.user() !== null);
    }
    this.restoring$ ??= this.http
      .post<LoginResponse>(`${this.base}/auth/refresh`, null, { headers: CSRF_HEADERS })
      .pipe(
        switchMap((r) => this.adopt(r)),
        map(() => true),
        catchError(() => {
          this.clearLocal();
          return of(false);
        }),
        tap(() => this.restored.set(true)),
        finalize(() => (this.restoring$ = null)),
        shareReplay(1),
      );
    return this.restoring$;
  }

  login(email: string, password: string): Observable<SessionUser> {
    return this.http.post<LoginResponse>(`${this.base}/auth/login`, { email, password }).pipe(
      catchError((e: unknown) => throwError(() => toApiProblem(e))),
      switchMap((r) => this.adopt(r)),
    );
  }

  /** Returns a usable token, refreshing it first when it is about to expire. Emits null when nobody is signed in. */
  getAccessToken(): Observable<string | null> {
    if (!this.token) return of(null);
    if (Date.now() < this.tokenExpiresAt - EXPIRY_SKEW_MS) return of(this.token);
    return this.refresh().pipe(
      catchError(() => {
        this.expire();
        return of(null);
      }),
    );
  }

  /** Rotates the refresh cookie and returns the new access token. Concurrent callers share one request. */
  refresh(): Observable<string> {
    if (!this.user()) {
      return throwError(() => new ApiProblem(401, 'UNAUTHENTICATED', '', null, []));
    }
    this.refreshing$ ??= this.http
      .post<LoginResponse>(`${this.base}/auth/refresh`, null, { headers: CSRF_HEADERS })
      .pipe(
        catchError((e: unknown) => throwError(() => toApiProblem(e))),
        switchMap((r) => this.adopt(r).pipe(map(() => r.accessToken))),
        finalize(() => (this.refreshing$ = null)),
        shareReplay(1),
      );
    return this.refreshing$;
  }

  /** Ends the session on the server (best effort) and locally, then opens the sign-in page. */
  signOut(): Observable<void> {
    return this.endServerSession().pipe(
      tap(() => {
        this.clearLocal();
        void this.router.navigate(['/login']);
      }),
    );
  }

  /** The session is no longer valid (refresh failed): forget it and ask the user to sign in again. */
  expire(): void {
    const wasSignedIn = this.user() !== null;
    const here = this.router.url;
    this.clearLocal();
    if (wasSignedIn) {
      this.notice.show('error', 'Your session has ended. Sign in again to continue.');
    }
    if (!here.startsWith('/login')) {
      const returnUrl = safeReturnUrl(here);
      void this.router.navigate(['/login'], returnUrl ? { queryParams: { returnUrl } } : {});
    }
  }

  /** The server revokes every session when the password changes, so the local session is dropped as well. */
  changePassword(currentPassword: string, newPassword: string): Observable<void> {
    return this.http.post<void>(`${this.base}/auth/change-password`, { currentPassword, newPassword }).pipe(
      catchError((e: unknown) => throwError(() => toApiProblem(e))),
      tap(() => this.clearLocal()),
      map(() => undefined),
    );
  }

  /** Accepts a login/refresh answer only for tenant users (platform operators use the admin portal); anyone else is signed out again at once. */
  private adopt(r: LoginResponse): Observable<SessionUser> {
    return defer(() => {
      if (r.user.userType !== 'TENANT') {
        return this.endServerSession().pipe(
          switchMap(() => throwError(() => new ApiProblem(403, 'PORTAL_NOT_ALLOWED', '', null, []))),
        );
      }
      this.token = r.accessToken;
      this.tokenExpiresAt = Date.now() + r.expiresIn * 1000;
      this.user.set(r.user);
      this.restored.set(true);
      return of(r.user);
    });
  }

  private endServerSession(): Observable<void> {
    return this.http.post<void>(`${this.base}/auth/logout`, null, { headers: CSRF_HEADERS }).pipe(
      catchError(() => of(undefined)),
      tap(() => this.clearLocal()),
      map(() => undefined),
    );
  }

  private clearLocal(): void {
    this.token = null;
    this.tokenExpiresAt = 0;
    this.user.set(null);
  }
}
