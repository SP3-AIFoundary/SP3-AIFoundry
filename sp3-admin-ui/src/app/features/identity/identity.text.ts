import { AccountStatus, DeliveryStatus } from './identity.models';

export const ACCOUNT_STATUSES: readonly AccountStatus[] = ['ACTIVE', 'INVITED', 'DEACTIVATED'];

export const ACCOUNT_STATUS_LABEL: Record<AccountStatus, string> = {
  ACTIVE: 'Active',
  INVITED: 'Invited',
  DEACTIVATED: 'Deactivated',
};

const ROLE_LABEL: Record<string, string> = {
  PLATFORM_ADMIN: 'Platform administrator',
  TENANT_OWNER: 'Owner',
  TENANT_ADMIN: 'Administrator',
  TENANT_MEMBER: 'Member',
  TENANT_REVIEWER: 'Reviewer',
};

export function roleLabel(code: string): string {
  return ROLE_LABEL[code] ?? code;
}

export function rolesText(codes: readonly string[]): string {
  return codes.length === 0 ? '—' : codes.map(roleLabel).join(', ');
}

/** Says honestly what happened to the invitation link. The link itself is never shown in the UI. */
export function deliveryMessage(status: DeliveryStatus): string {
  return status === 'WRITTEN_TO_LOCAL_FILE'
    ? 'Development mode: no e-mail was sent. The invitation link was written to the invitations folder of the server.'
    : 'The invitation was created but could not be delivered, because no delivery channel is configured. Send it again once delivery is set up.';
}
