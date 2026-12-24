import { EvidenceChunk } from '../access/access.models';

/** Mirrors the assistant API (sp3-documentation/EPIC-08-backend-assistants.md). */
export type AssistantStatus = 'DRAFT' | 'PUBLISHED' | 'ARCHIVED';
export type AssistantStatusFilter = 'OPEN' | AssistantStatus | 'ALL';
export type VersionState = 'DRAFT' | 'PUBLISHED' | 'SUPERSEDED';
export type AccessMode = 'ALL' | 'RESTRICTED';
export type PrincipalType = 'ROLE' | 'DEPARTMENT';

export interface AssistantSummary {
  assistantId: string;
  name: string;
  description: string | null;
  status: AssistantStatus;
  accessMode: AccessMode;
  currentVersionNumber: number | null;
  hasDraft: boolean;
  needsAttention: boolean;
  createdAt: string;
  updatedAt: string;
  archivedAt: string | null;
  /** Sent back as If-Match on every change. */
  version: number;
}

export interface Issue {
  code: string;
  field: string;
  message: string;
}

export interface ModelRef {
  modelId: string;
  displayName: string;
  providerCode: string;
  available: boolean;
}

export interface KnowledgeBaseRef {
  knowledgeBaseId: string;
  name: string;
  status: string;
}

export interface AssistantVersion {
  versionId: string;
  versionNumber: number;
  state: VersionState;
  instructions: string;
  model: ModelRef | null;
  maxOutputTokens: number | null;
  temperature: number | null;
  retrievalLimit: number;
  minSimilarity: number | null;
  abstainMessage: string | null;
  knowledgeBases: KnowledgeBaseRef[];
  createdAt: string;
  updatedAt: string;
  publishedAt: string | null;
}

export interface VersionSummary {
  versionId: string;
  versionNumber: number;
  state: VersionState;
  createdAt: string;
  publishedAt: string | null;
}

export interface AssistantDetail {
  summary: AssistantSummary;
  published: AssistantVersion | null;
  draft: AssistantVersion | null;
  draftIssues: Issue[];
  publishedIssues: Issue[];
}

export interface AssistantListParams {
  page: number;
  size: number;
  status: AssistantStatusFilter;
  q?: string;
}

export interface CreateAssistantBody {
  name: string;
  description?: string;
}

/** The whole editable draft; fields left out are cleared (retrievalLimit returns to 8). */
export interface UpdateAssistantBody {
  name: string;
  description: string | null;
  instructions: string;
  modelId: string | null;
  maxOutputTokens: number | null;
  temperature: number | null;
  retrievalLimit: number;
  minSimilarity: number | null;
  abstainMessage: string | null;
  knowledgeBaseIds: string[];
}

export interface PrincipalRef {
  type: PrincipalType;
  id: string;
}

export interface PrincipalEntry extends PrincipalRef {
  name: string;
}

export interface AssistantAccess {
  assistantId: string;
  mode: AccessMode;
  principals: PrincipalEntry[];
  /** The assistant version; sent back as If-Match. */
  version: number;
}

export interface RoleOption {
  roleId: string;
  code: string;
  name: string;
  description: string;
}

/** An entry of GET /api/v1/models?purpose=CHAT. */
export interface ChatModelOption {
  modelId: string;
  provider: string;
  displayName: string;
  maxOutputTokens: number | null;
}

export interface PlaygroundResult {
  assistantId: string;
  versionNumber: number;
  state: VersionState;
  results: EvidenceChunk[];
  bestScore: number | null;
  sufficient: boolean;
  abstainMessage: string | null;
}
