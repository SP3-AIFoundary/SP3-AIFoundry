/**
 * Accepts only an in-app path as a post-sign-in destination. Anything that could leave the application
 * (absolute URLs, protocol-relative "//host", backslashes, control characters) is refused, which prevents open redirects.
 */
export function safeReturnUrl(url: string | null | undefined): string | null {
  if (!url || url.length > 2000) return null;
  if (!url.startsWith('/') || url.startsWith('//') || url.includes('\\')) return null;
  // eslint-disable-next-line no-control-regex
  if (/[\u0000-\u001f\u007f]/.test(url)) return null;
  const path = url.split(/[?#]/)[0];
  if (path === '/login' || path === '/change-password' || path === '/accept-invitation') return null;
  return url;
}
