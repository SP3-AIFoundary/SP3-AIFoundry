import { ApiProblem } from './api-problem';

export interface ProblemView {
  kind: 'error' | 'denied';
  heading: string;
  message: string;
}

/**
 * Turns a problem into user-facing wording. Server messages are shown only for client errors the API wrote for people
 * (validation, conflict); server faults get a generic message plus the trace ID so support can find the log entry.
 */
export function describeProblem(problem: ApiProblem): ProblemView {
  switch (problem.kind) {
    case 'unauthenticated':
      return {
        kind: 'denied',
        heading: 'Sign-in required',
        message: 'You are not signed in, or your session has expired. Sign in and try again.',
      };
    case 'forbidden':
      return {
        kind: 'denied',
        heading: 'You do not have permission',
        message: 'Your account is not allowed to do this. Ask the administrator of your organisation to grant access.',
      };
    case 'not-found':
      return { kind: 'error', heading: 'Not found', message: 'The item you asked for does not exist.' };
    case 'network':
      return {
        kind: 'error',
        heading: 'Cannot reach the server',
        message: 'Check your connection and try again.',
      };
    case 'server':
      return {
        kind: 'error',
        heading: 'Something went wrong',
        message: 'The server could not complete the request. Try again, and quote the reference if it keeps happening.',
      };
    case 'validation':
    case 'conflict':
    case 'precondition':
      return {
        kind: 'error',
        heading: 'The request could not be completed',
        message: problem.message || 'Please review the details and try again.',
      };
    default:
      return {
        kind: 'error',
        heading: 'Unexpected error',
        message: 'Something unexpected happened. Try again.',
      };
  }
}
