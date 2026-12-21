/** Authentication endpoints the server serves without a bearer token. They never carry one and never trigger a token refresh. */
const PUBLIC_AUTH_PATHS = ['/auth/login', '/auth/refresh', '/auth/logout', '/auth/invitations/accept'] as const;

export function isApiCall(url: string, base: string): boolean {
  return url === base || url.startsWith(base + '/');
}

export function isPublicAuthCall(url: string, base: string): boolean {
  const path = url.split('?')[0];
  return PUBLIC_AUTH_PATHS.some((p) => path === base + p);
}

/** Header the server requires on the cookie-based endpoints (refresh, logout); a cross-site form cannot send it. */
export const CSRF_HEADERS = { 'X-Requested-With': 'XMLHttpRequest' } as const;
