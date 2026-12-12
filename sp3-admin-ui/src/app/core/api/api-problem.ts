import { HttpErrorResponse } from '@angular/common/http';

export interface FieldIssue {
  field: string;
  message: string;
}

export type ProblemKind =
  | 'unauthenticated'
  | 'forbidden'
  | 'not-found'
  | 'validation'
  | 'conflict'
  | 'precondition'
  | 'network'
  | 'server'
  | 'unknown';

/** Client-side form of the API error contract {code, message, traceId, details[]}. */
export class ApiProblem {
  constructor(
    readonly status: number,
    readonly code: string,
    readonly message: string,
    readonly traceId: string | null,
    readonly details: FieldIssue[],
  ) {}

  get kind(): ProblemKind {
    if (this.status === 0) return 'network';
    if (this.status === 401) return 'unauthenticated';
    if (this.status === 403) return 'forbidden';
    if (this.status === 404) return 'not-found';
    if (this.status === 400) return 'validation';
    if (this.status === 409) return 'conflict';
    if (this.status === 428) return 'precondition';
    if (this.status >= 500) return 'server';
    return 'unknown';
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

/** Converts anything thrown by HttpClient into an {@link ApiProblem}. Never throws. */
export function toApiProblem(error: unknown): ApiProblem {
  if (error instanceof ApiProblem) {
    return error;
  }
  if (error instanceof HttpErrorResponse) {
    const body: unknown = error.error;
    if (isRecord(body) && typeof body['code'] === 'string') {
      const rawDetails = Array.isArray(body['details']) ? (body['details'] as unknown[]) : [];
      const details: FieldIssue[] = rawDetails
        .filter(isRecord)
        .filter((d) => typeof d['field'] === 'string' && typeof d['message'] === 'string')
        .map((d) => ({ field: d['field'] as string, message: d['message'] as string }));
      return new ApiProblem(
        error.status,
        body['code'],
        typeof body['message'] === 'string' ? body['message'] : '',
        typeof body['traceId'] === 'string' ? body['traceId'] : null,
        details,
      );
    }
    const code = error.status === 0 ? 'NETWORK_ERROR' : 'HTTP_' + error.status;
    return new ApiProblem(error.status, code, '', null, []);
  }
  return new ApiProblem(-1, 'UNKNOWN', '', null, []);
}
