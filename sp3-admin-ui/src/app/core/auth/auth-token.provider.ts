import { InjectionToken } from '@angular/core';
import { Observable, of } from 'rxjs';

/**
 * Integration point with EPIC-02 (Authentication and RBAC).
 *
 * The UI does not implement any login. EPIC-02 supplies the real provider (for example an OIDC client) by
 * overriding {@link AUTH_TOKEN_PROVIDER}. Until then no token is attached, so the API answers 401 and the UI shows
 * its "sign-in required" state. Tokens must never be stored in localStorage or exposed in logs.
 */
export interface AuthTokenProvider {
  getAccessToken(): Observable<string | null>;
}

export const AUTH_TOKEN_PROVIDER = new InjectionToken<AuthTokenProvider>('AUTH_TOKEN_PROVIDER', {
  providedIn: 'root',
  factory: () => ({ getAccessToken: () => of(null) }),
});
