/** Mirrors the Platform Core identity management API (sp3-documentation/EPIC-02-user-management.md). */
export type AccountStatus = 'INVITED' | 'ACTIVE' | 'DEACTIVATED';
export type DeliveryStatus = 'WRITTEN_TO_LOCAL_FILE' | 'NOT_DELIVERED';

export interface TenantMember {
  userId: string;
  email: string;
  displayName: string;
  /** Membership status in the tenant. */
  status: AccountStatus;
  /** The account's own status. */
  accountStatus: AccountStatus;
  roles: string[];
  joinedAt: string;
  lastLoginAt: string | null;
  invitationExpiresAt: string | null;
}

export interface PlatformUser {
  userId: string;
  email: string;
  displayName: string;
  status: AccountStatus;
  roles: string[];
  lastLoginAt: string | null;
  invitationExpiresAt: string | null;
}

/** The invitation link itself is never returned by the API. */
export interface InvitationInfo {
  expiresAt: string;
  deliveryStatus: DeliveryStatus;
}

export interface InvitedTenantMember {
  user: TenantMember;
  invitation: InvitationInfo;
}

export interface InvitedPlatformUser {
  user: PlatformUser;
  invitation: InvitationInfo;
}

export interface UserListParams {
  page: number;
  size: number;
  status?: AccountStatus;
  q?: string;
}
