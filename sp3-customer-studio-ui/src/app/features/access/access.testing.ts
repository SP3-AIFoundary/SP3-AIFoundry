import { Department, DepartmentDetail, DepartmentMember, DocumentAccess, SearchResult, TenantMember } from './access.models';

export function makeDepartment(overrides: Partial<Department> = {}): Department {
  return {
    departmentId: 'dep-1',
    name: 'Finance',
    description: 'Money people',
    memberCount: 1,
    createdAt: '2026-12-20T10:00:00Z',
    updatedAt: '2026-12-21T10:00:00Z',
    version: 2,
    ...overrides,
  };
}

export function makeMember(overrides: Partial<DepartmentMember> = {}): DepartmentMember {
  return { userId: 'u-1', email: 'ann@acme.test', displayName: 'Ann Accountant', status: 'ACTIVE', ...overrides };
}

export function makeTenantMember(overrides: Partial<TenantMember> = {}): TenantMember {
  return { userId: 'u-9', email: 'bob@acme.test', displayName: 'Bob Builder', status: 'ACTIVE', ...overrides };
}

export function makeDepartmentDetail(overrides: Partial<DepartmentDetail> = {}): DepartmentDetail {
  const members = overrides.members ?? [makeMember()];
  return { department: makeDepartment({ memberCount: members.length }), members, ...overrides };
}

export function makeAccess(overrides: Partial<DocumentAccess> = {}): DocumentAccess {
  return { documentId: 'doc-1', mode: 'TENANT', principals: [], version: 4, ...overrides };
}

export function makeSearch(overrides: Partial<SearchResult> = {}): SearchResult {
  return {
    results: [
      {
        rank: 1,
        score: 0.91,
        text: 'Refunds are paid within 14 days.',
        source: { documentId: 'doc-7', fileName: 'Policy.pdf', versionNumber: 2, pageNumber: 3, sectionPath: 'Refunds', chunkId: 'ch-1', knowledgeBaseId: 'kb-1' },
      },
    ],
    bestScore: 0.91,
    sufficient: true,
    ...overrides,
  };
}
