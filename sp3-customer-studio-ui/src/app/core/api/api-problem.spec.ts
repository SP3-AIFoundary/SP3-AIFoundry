import { HttpErrorResponse } from '@angular/common/http';
import { ApiProblem, toApiProblem } from './api-problem';
import { describeProblem } from './problem-view';

describe('toApiProblem', () => {
  it('parses the API error contract', () => {
    const p = toApiProblem(
      new HttpErrorResponse({
        status: 400,
        error: { code: 'VALIDATION_FAILED', message: 'bad', traceId: 't-1', details: [{ field: 'slug', message: 'no' }] },
      }),
    );
    expect(p.code).toBe('VALIDATION_FAILED');
    expect(p.kind).toBe('validation');
    expect(p.traceId).toBe('t-1');
    expect(p.details).toEqual([{ field: 'slug', message: 'no' }]);
  });

  it('classifies a network failure', () => {
    const p = toApiProblem(new HttpErrorResponse({ status: 0, error: new ProgressEvent('error') }));
    expect(p.kind).toBe('network');
    expect(p.code).toBe('NETWORK_ERROR');
  });

  it('does not trust non-contract bodies such as proxy HTML pages', () => {
    const p = toApiProblem(new HttpErrorResponse({ status: 502, error: '<html>Bad gateway at 10.0.0.1</html>' }));
    expect(p.kind).toBe('server');
    expect(p.message).toBe('');
    expect(describeProblem(p).message).not.toContain('10.0.0.1');
  });

  it('ignores malformed details entries', () => {
    const p = toApiProblem(
      new HttpErrorResponse({ status: 400, error: { code: 'X', details: [null, { field: 1 }, { field: 'a', message: 'b' }] } }),
    );
    expect(p.details).toEqual([{ field: 'a', message: 'b' }]);
  });

  it('maps status codes to kinds', () => {
    const kinds: [number, string][] = [
      [401, 'unauthenticated'],
      [403, 'forbidden'],
      [404, 'not-found'],
      [409, 'conflict'],
      [428, 'precondition'],
      [500, 'server'],
    ];
    for (const [status, kind] of kinds) {
      expect(toApiProblem(new HttpErrorResponse({ status })).kind).toBe(kind);
    }
  });

  it('passes an ApiProblem through and never throws on unknown input', () => {
    const original = new ApiProblem(409, 'X', 'm', null, []);
    expect(toApiProblem(original)).toBe(original);
    expect(toApiProblem(new Error('boom')).code).toBe('UNKNOWN');
    expect(toApiProblem(undefined).code).toBe('UNKNOWN');
  });
});

describe('describeProblem', () => {
  it('uses permission wording for 401 and 403', () => {
    expect(describeProblem(new ApiProblem(401, 'UNAUTHENTICATED', '', null, [])).heading).toBe('Sign-in required');
    expect(describeProblem(new ApiProblem(403, 'FORBIDDEN', '', null, [])).kind).toBe('denied');
  });

  it('shows server wording for conflicts but hides server-fault internals', () => {
    expect(describeProblem(new ApiProblem(409, 'C', 'Already exists.', null, [])).message).toBe('Already exists.');
    expect(describeProblem(new ApiProblem(500, 'INTERNAL_ERROR', 'secret detail', null, [])).message).not.toContain('secret');
  });
});
