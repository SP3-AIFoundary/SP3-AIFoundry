import { InjectionToken } from '@angular/core';

/**
 * Base path of the Platform Core API. Same-origin by default (the dev server proxies /api to the service).
 * Holds no secrets; a deployment can override it with a provider, never with credentials.
 */
export const API_BASE_URL = new InjectionToken<string>('API_BASE_URL', {
  providedIn: 'root',
  factory: () => '/api/v1',
});
