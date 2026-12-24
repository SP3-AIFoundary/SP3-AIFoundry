import { Page } from '../knowledge/knowledge.models';

/** Mirrors the EPIC-07 API (sp3-documentation/EPIC-07-backend-retrieval.md). */
export type AccessMode = 'TENANT' | 'RESTRICTED';
export type PrincipalType = 'USER' | 'DEPARTMENT';

export interface Department {
  departmentId: string;
  name: string;
  description: string | null;
  memberCount: number;
  createdAt: string;
  updatedAt: string;
  /** Sent back as If-Match on rename, member change and delete. */
  version: number;
}

export interface DepartmentMember {
  userId: string;
  email: string;
  displayName: string;
  status: string;
}

export interface DepartmentDetail {
  department: Department;
  members: DepartmentMember[];
}

export type DepartmentPage = Page<Department>;

export interface TenantMember {
  userId: string;
  email: string;
  displayName: string;
  status: string;
}

export interface PrincipalRef {
  type: PrincipalType;
  id: string;
}

export interface Principal extends PrincipalRef {
  /** Department name, or the user's display name. */
  name: string;
  email: string | null;
}

export interface DocumentAccess {
  documentId: string;
  mode: AccessMode;
  principals: Principal[];
  /** Document version; sent back as If-Match. */
  version: number;
}

export interface SearchSource {
  documentId: string;
  fileName: string;
  versionNumber: number;
  pageNumber: number | null;
  sectionPath: string | null;
  chunkId: string;
  knowledgeBaseId: string;
}

export interface EvidenceChunk {
  rank: number;
  score: number;
  text: string;
  source: SearchSource;
}

export interface SearchResult {
  results: EvidenceChunk[];
  bestScore: number | null;
  sufficient: boolean;
}

export interface SearchBody {
  knowledgeBaseIds: string[];
  query: string;
  limit?: number;
}
