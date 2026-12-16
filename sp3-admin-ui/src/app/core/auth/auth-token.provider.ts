import { InjectionToken } from '@angular/core';
import { Observable, of } from 'rxjs';

/**
 * Source of the bearer token for API calls. {@link SessionService} (EPIC-02) is the real implementation and is bound to this
 * token in app.config. The token is kept in memory only: never in localStorage, never logged.
 */
export interface AuthTokenProvider {
  getAccessToken(): Observable<string | null>;
}

export const AUTH_TOKEN_PROVIDER = new InjectionToken<AuthTokenProvider>('AUTH_TOKEN_PROVIDER', {
  providedIn: 'root',
  factory: () => ({ getAccessToken: () => of(null) }), // tests and tools; the app binds SessionService
});
