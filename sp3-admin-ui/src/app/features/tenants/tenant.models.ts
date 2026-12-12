/** Mirrors the Platform Core API contract (sp3-documentation/EPIC-01-backend-api.md). */
export type TenantStatus = 'PENDING' | 'ACTIVE' | 'SUSPENDED' | 'CLOSED';

export interface Tenant {
  tenantId: string;
  name: string;
  slug: string;
  status: TenantStatus;
  description: string | null;
  ownerContactEmail: string;
  createdAt: string;
  updatedAt: string;
  createdBy: string;
  updatedBy: string;
  /** Optimistic-lock version; sent back as the If-Match ETag on updates. */
  version: number;
  /** Derived by the server from the lifecycle policy; the UI never duplicates the matrix. */
  allowedTransitions: TenantStatus[];
}

export interface Page<T> {
  items: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export type SortField = 'name' | 'slug' | 'status' | 'createdAt' | 'updatedAt';

export interface TenantListParams {
  page: number;
  size: number;
  /** "field,asc" or "field,desc" */
  sort: string;
  status?: TenantStatus;
  q?: string;
  /** Local calendar dates (YYYY-MM-DD); converted to instants by the API client. */
  createdFrom?: string;
  createdTo?: string;
}

export interface CreateTenantBody {
  name: string;
  slug: string;
  ownerContactEmail: string;
  description?: string;
}

export interface UpdateTenantBody {
  name?: string;
  description?: string;
  ownerContactEmail?: string;
}

export interface ChangeStatusBody {
  status: TenantStatus;
  reason?: string;
}
