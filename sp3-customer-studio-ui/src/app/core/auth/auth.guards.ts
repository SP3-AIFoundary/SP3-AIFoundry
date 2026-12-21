import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { map } from 'rxjs';
import { SessionService } from './session.service';

/** Needs a signed-in tenant user; sends anyone else to sign in, and a user who must change the password to do that first. */
export const authGuard: CanActivateFn = (_route, state) => {
  const session = inject(SessionService);
  const router = inject(Router);
  return session.ensureRestored().pipe(
    map((signedIn) => {
      if (!signedIn) {
        return router.createUrlTree(['/login'], state.url === '/' ? {} : { queryParams: { returnUrl: state.url } });
      }
      return session.user()?.mustChangePassword ? router.createUrlTree(['/change-password']) : true;
    }),
  );
};

/** Needs a signed-in user, including one who must still change the password (used by the change-password page itself). */
export const signedInGuard: CanActivateFn = (_route, state) => {
  const session = inject(SessionService);
  const router = inject(Router);
  return session.ensureRestored().pipe(
    map((signedIn) =>
      signedIn ? true : router.createUrlTree(['/login'], { queryParams: { returnUrl: state.url } }),
    ),
  );
};

/** For the sign-in page: someone who is already signed in is sent on instead. */
export const guestGuard: CanActivateFn = () => {
  const session = inject(SessionService);
  const router = inject(Router);
  return session.ensureRestored().pipe(
    map((signedIn) => {
      if (!signedIn) return true;
      return router.createUrlTree([session.user()?.mustChangePassword ? '/change-password' : '/knowledge-bases']);
    }),
  );
};

/** Hides a page from users without any of the permissions. The server enforces the same rule on the data. */
export function permissionGuard(...anyOf: string[]): CanActivateFn {
  return () => {
    const session = inject(SessionService);
    const router = inject(Router);
    return session
      .ensureRestored()
      .pipe(map((signedIn) => (signedIn && session.hasAny(...anyOf) ? true : router.createUrlTree(['/forbidden']))));
  };
}
