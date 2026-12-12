import { TenantStatus } from './tenant.models';

export const TENANT_STATUSES: readonly TenantStatus[] = ['PENDING', 'ACTIVE', 'SUSPENDED', 'CLOSED'];

export const STATUS_LABEL: Record<TenantStatus, string> = {
  PENDING: 'Pending',
  ACTIVE: 'Active',
  SUSPENDED: 'Suspended',
  CLOSED: 'Closed',
};

/** Button wording for a transition. Which transitions exist is decided by the server (allowedTransitions). */
export function transitionLabel(from: TenantStatus, to: TenantStatus): string {
  if (to === 'ACTIVE') return from === 'SUSPENDED' ? 'Reactivate' : 'Activate';
  if (to === 'SUSPENDED') return 'Suspend';
  if (to === 'CLOSED') return 'Close tenant';
  return STATUS_LABEL[to];
}

export function transitionDescription(from: TenantStatus, to: TenantStatus): string {
  switch (to) {
    case 'ACTIVE':
      return from === 'SUSPENDED'
        ? 'The tenant will become Active again.'
        : 'The tenant will become Active.';
    case 'SUSPENDED':
      return 'The tenant will be suspended. It can be reactivated later.';
    case 'CLOSED':
      return 'The tenant will be closed.';
    default:
      return `The tenant will become ${STATUS_LABEL[to]}.`;
  }
}

/** Mirrors decision D-10 (reason mandatory for SUSPENDED and CLOSED). The server remains authoritative. */
export function reasonRequired(to: TenantStatus): boolean {
  return to === 'SUSPENDED' || to === 'CLOSED';
}
