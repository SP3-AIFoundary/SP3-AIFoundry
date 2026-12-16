import {
  ApplicationConfig,
  provideBrowserGlobalErrorListeners,
  provideZonelessChangeDetection,
} from '@angular/core';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { provideRouter, withComponentInputBinding } from '@angular/router';
import { AUTH_TOKEN_PROVIDER } from './core/auth/auth-token.provider';
import { authInterceptor } from './core/auth/auth.interceptor';
import { SessionService } from './core/auth/session.service';
import { unauthorizedInterceptor } from './core/auth/unauthorized.interceptor';
import { routes } from './app.routes';

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideZonelessChangeDetection(),
    provideRouter(routes, withComponentInputBinding()),
    // unauthorizedInterceptor must stay first (outermost): its repeat of a request has to pass through authInterceptor again.
    provideHttpClient(withInterceptors([unauthorizedInterceptor, authInterceptor])),
    { provide: AUTH_TOKEN_PROVIDER, useExisting: SessionService },
  ],
};
