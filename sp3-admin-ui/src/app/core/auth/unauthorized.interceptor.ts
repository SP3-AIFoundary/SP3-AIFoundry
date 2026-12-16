import { HttpContextToken, HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { catchError, switchMap, throwError } from 'rxjs';
import { API_BASE_URL } from '../config/api-config';
import { isApiCall, isPublicAuthCall } from './auth-urls';
import { SessionService } from './session.service';

const RETRIED = new HttpContextToken<boolean>(() => false);

/**
 * When the API answers 401 to a signed-in call (the access token was rejected, for example because the user was
 * deactivated or the token expired), refresh the session once and repeat the request. If the refresh fails, or the repeat
 * is refused again, the session is over: the user is sent to sign in. Public authentication calls are left alone (a 401 from
 * /auth/login simply means bad credentials). Must be the OUTERMOST interceptor so the repeat passes through the
 * token-attaching one again.
 */
export const unauthorizedInterceptor: HttpInterceptorFn = (req, next) => {
  const base = inject(API_BASE_URL);
  const session = inject(SessionService);
  if (!isApiCall(req.url, base) || isPublicAuthCall(req.url, base)) {
    return next(req);
  }
  return next(req).pipe(
    catchError((error: unknown) => {
      if (!(error instanceof HttpErrorResponse) || error.status !== 401 || req.context.get(RETRIED)) {
        return throwError(() => error);
      }
      return session.refresh().pipe(
        catchError(() => {
          session.expire();
          return throwError(() => error);
        }),
        switchMap(() =>
          next(req.clone({ context: req.context.set(RETRIED, true) })).pipe(
            catchError((retryError: unknown) => {
              if (retryError instanceof HttpErrorResponse && retryError.status === 401) {
                session.expire();
              }
              return throwError(() => retryError);
            }),
          ),
        ),
      );
    }),
  );
};
