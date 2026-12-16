import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, map, throwError } from 'rxjs';
import { toApiProblem } from '../api/api-problem';
import { API_BASE_URL } from '../config/api-config';

@Injectable({ providedIn: 'root' })
export class InvitationApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);

  /** Public endpoint: the invitation token is the credential. Unknown, used, revoked and expired tokens look the same. */
  accept(token: string, password: string): Observable<void> {
    return this.http.post<void>(`${this.base}/auth/invitations/accept`, { token, password }).pipe(
      catchError((e: unknown) => throwError(() => toApiProblem(e))),
      map(() => undefined),
    );
  }
}
