import { HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { switchMap } from 'rxjs';
import { API_BASE_URL } from '../config/api-config';
import { isPublicAuthCall } from './auth-urls';
import { AUTH_TOKEN_PROVIDER } from './auth-token.provider';

/** Adds the bearer token (when one exists) to calls to the Platform Core API only, never to other origins. */
export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const base = inject(API_BASE_URL);
  const tokens = inject(AUTH_TOKEN_PROVIDER);
  if (!req.url.startsWith(base) || isPublicAuthCall(req.url, base)) {
    return next(req);
  }
  return tokens
    .getAccessToken()
    .pipe(switchMap((token) => next(token ? req.clone({ setHeaders: { Authorization: `Bearer ${token}` } }) : req)));
};
