import { UrlMatchResult, UrlSegment } from '@angular/router';

/** Matches /chat and /chat/:id as one route, so the page is kept when the person moves from one conversation to another. */
export function chatMatcher(segments: UrlSegment[]): UrlMatchResult | null {
  if (segments.length === 0 || segments.length > 2 || segments[0].path !== 'chat') return null;
  return segments.length === 2 ? { consumed: segments, posParams: { id: segments[1] } } : { consumed: segments };
}
