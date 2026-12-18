import { ModelPurpose, ModelStatus, ProviderStatus } from './model.models';

export const PURPOSE_LABEL: Record<ModelPurpose, string> = { CHAT: 'Chat', EMBEDDING: 'Embedding' };
export const STATUS_LABEL: Record<ProviderStatus | ModelStatus, string> = { ACTIVE: 'Active', DISABLED: 'Disabled' };

/** Maps the API's model-specific conflict codes to wording that tells the operator what to do next. */
const CODE_HINT: Record<string, string> = {
  PROVIDER_NOT_APPROVED: 'Record the approval of this provider before activating it.',
  PROVIDER_SECRET_MISSING: 'Set a secret reference for this provider before activating it.',
  PROVIDER_NOT_ACTIVE: 'The provider of this model is not active.',
  MODEL_NOT_ACTIVE: 'This model is not active.',
  TENANT_CLOSED: 'The tenant is closed and cannot be changed.',
  PROVIDER_CODE_CONFLICT: 'A provider with this code already exists.',
  MODEL_CODE_CONFLICT: 'This provider already has a model with this code.',
  PROVIDER_VERSION_CONFLICT: 'Someone else changed this provider. Reload and try again.',
  MODEL_VERSION_CONFLICT: 'Someone else changed this model. Reload and try again.',
};

export function codeHint(code: string): string | null {
  return CODE_HINT[code] ?? null;
}

export function capabilitiesText(m: {
  supportsChat: boolean;
  supportsEmbedding: boolean;
  supportsStreaming: boolean;
  supportsStructuredOutput: boolean;
}): string {
  const parts = [
    m.supportsChat && 'Chat',
    m.supportsEmbedding && 'Embedding',
    m.supportsStreaming && 'Streaming',
    m.supportsStructuredOutput && 'Structured output',
  ].filter((x): x is string => typeof x === 'string');
  return parts.length === 0 ? '—' : parts.join(', ');
}

/** Plain-language reading of the gateway's normalised error codes, for the connection test. */
const GATEWAY_ERROR_TEXT: Record<string, string> = {
  AUTH_FAILED: 'The provider rejected the key. Check the key behind the secret reference.',
  TIMEOUT: 'The provider did not answer in time.',
  PROVIDER_UNAVAILABLE: 'The provider could not be reached or reported a fault.',
  RATE_LIMITED: 'The provider is limiting requests. Try again shortly.',
  BAD_REQUEST: 'The provider refused the request. Check the model code.',
  SECRET_UNAVAILABLE: 'The secret could not be read. For a local reference (env:NAME) the variable must be set and the server must run with the local profile.',
  NO_ADAPTER: 'This provider has no adapter in this version of the platform.',
  CIRCUIT_OPEN: 'Calls to this provider are paused after repeated failures. Try again in a minute.',
  PROVIDER_ERROR: 'The provider answered in a form the platform could not use.',
};

export function gatewayErrorText(code: string | null): string {
  return (code && GATEWAY_ERROR_TEXT[code]) || 'The test call failed.';
}
