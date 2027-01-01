export type AuditOutcome = 'SUCCESS' | 'FAILURE' | 'DENIED';
export type ActorKind = 'USER' | 'PLATFORM_OPERATOR' | 'SYSTEM';

/** One audit entry. Details hold ids, codes and counts only (the server never stores content there). */
export interface AuditEntry {
  auditId: string;
  occurredAt: string;
  actorUserId: string | null;
  actorName: string | null;
  actorKind: ActorKind;
  action: string;
  resourceType: string;
  resourceId: string | null;
  outcome: AuditOutcome;
  details: Record<string, unknown>;
  traceId: string | null;
}

export interface AuditPage {
  items: AuditEntry[];
  nextCursor: string | null;
  from: string;
  to: string;
  limit: number;
}

export interface AuditQuery {
  from?: string;
  to?: string;
  action?: string;
  outcome?: AuditOutcome | '';
  resourceType?: string;
  resourceId?: string;
}

export interface Bound {
  minDays: number | null;
  maxDays: number | null;
}

export interface RetentionView {
  conversationDays: number | null;
  usageRecordDays: number | null;
  bounds: { conversation: Bound; usageRecord: Bound };
  version: number;
  updatedAt: string | null;
  note: string;
}

export interface RetentionBody {
  conversationDays: number | null;
  usageRecordDays: number | null;
}

export interface LegalHoldView {
  active: boolean;
  reason: string | null;
  placedAt: string | null;
  placedByName: string | null;
  liftedAt: string | null;
  liftedByName: string | null;
  version: number;
  note: string;
}

export interface LegalHoldBody {
  active: boolean;
  reason: string | null;
}
