/** Mirrors the Platform Core authentication API (sp3-documentation/EPIC-02-backend-auth.md). */
export type UserType = 'PLATFORM' | 'TENANT';

export interface SessionUser {
  userId: string;
  email: string;
  displayName: string;
  userType: UserType;
  tenantId: string | null;
  /** True until the user has replaced an initial password. The server grants no permissions meanwhile. */
  mustChangePassword: boolean;
  roles: string[];
  /** For adapting the UI only. The server authorises every request on its own. */
  permissions: string[];
}

export interface LoginResponse {
  accessToken: string;
  tokenType: string;
  /** Seconds until the access token expires. */
  expiresIn: number;
  mustChangePassword: boolean;
  user: SessionUser;
}
