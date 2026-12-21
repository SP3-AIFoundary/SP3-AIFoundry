import { errorCodeText, isAwaitingIndex, isInProgress, PROCESSING_LABEL } from './document.text';

describe('indexing wording', () => {
  it('has a label for INDEXED and treats only READY as waiting for the index', () => {
    expect(PROCESSING_LABEL.INDEXED).toBe('Indexed');
    expect(isAwaitingIndex('READY')).toBe(true);
    expect(isAwaitingIndex('INDEXED')).toBe(false);
    expect(isAwaitingIndex('FAILED')).toBe(false);
    expect(isAwaitingIndex(null)).toBe(false);
    expect(isInProgress('INDEXED')).toBe(false);
  });

  it('explains the embedding failure codes in plain language', () => {
    expect(errorCodeText('EMBEDDING_NOT_CONFIGURED')).toContain('embedding model is not available');
    expect(errorCodeText('EMBEDDING_FAILED')).toContain('could not be indexed');
    expect(errorCodeText('EMBEDDING_DIMENSION_MISMATCH')).toContain('unexpected size');
  });
});
