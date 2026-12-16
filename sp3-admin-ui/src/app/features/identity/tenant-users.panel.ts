import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, effect, inject, input, signal, untracked } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { validationMessage } from '../../shared/form-messages';
import { StateMessage } from '../../shared/state-message';
import { Tenant } from '../tenants/tenant.models';
import { notBlank } from '../tenants/tenant.validation';
import { IdentityAdminApi } from './identity.api';
import { DeliveryStatus, TenantMember } from './identity.models';
import { ACCOUNT_STATUS_LABEL, deliveryMessage, rolesText } from './identity.text';
import { Page } from '../tenants/tenant.models';

const PAGE_SIZE = 20;
type Phase = 'loading' | 'ready' | 'error';

/**
 * "Users" section of the tenant page: the tenant's users (read only) and the invitation of its initial owner.
 * Shown only to operators who hold PLATFORM_TENANT_USER_READ; the server enforces the same permission.
 */
@Component({
  selector: 'app-tenant-users-panel',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, ReactiveFormsModule, StateMessage],
  templateUrl: './tenant-users.panel.html',
})
export class TenantUsersPanel {
  readonly tenant = input.required<Tenant>();

  private readonly api = inject(IdentityAdminApi);
  private readonly session = inject(SessionService);

  protected readonly statusLabel = ACCOUNT_STATUS_LABEL;
  protected readonly rolesText = rolesText;
  protected readonly tenantId = computed(() => this.tenant().tenantId);
  protected readonly canRead = computed(() => this.session.has('PLATFORM_TENANT_USER_READ'));
  protected readonly canInvite = computed(
    () => this.session.has('PLATFORM_TENANT_MANAGE') && ['PENDING', 'ACTIVE'].includes(this.tenant().status),
  );

  protected readonly phase = signal<Phase>('loading');
  protected readonly data = signal<Page<TenantMember> | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly page = signal(0);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });

  protected readonly ownerName = inject(NonNullableFormBuilder).control('', [
    Validators.required,
    notBlank,
    Validators.maxLength(200),
  ]);
  protected readonly inviteSubmitted = signal(false);
  protected readonly inviting = signal(false);
  protected readonly inviteBanner = signal<{ heading: string; message: string; traceId: string | null } | null>(null);
  protected readonly inviteResult = signal<{ delivery: DeliveryStatus; expiresAt: string } | null>(null);

  private sub?: Subscription;

  constructor() {
    effect(() => {
      const id = this.tenantId();
      if (!this.canRead()) return;
      untracked(() => {
        this.page.set(0);
        this.load(id);
      });
    });
  }

  protected nameError(): string | null {
    const c = this.ownerName;
    return c.invalid && (c.touched || this.inviteSubmitted()) ? validationMessage(c) : null;
  }

  protected reload(): void {
    this.load(this.tenantId());
  }

  protected goTo(page: number): void {
    this.page.set(page);
    this.load(this.tenantId());
  }

  private load(id: string): void {
    this.sub?.unsubscribe();
    this.phase.set('loading');
    this.problem.set(null);
    this.sub = this.api.tenantUsers(id, { page: this.page(), size: PAGE_SIZE }).subscribe({
      next: (d) => {
        this.data.set(d);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  protected invite(): void {
    this.inviteSubmitted.set(true);
    this.inviteBanner.set(null);
    this.inviteResult.set(null);
    if (this.ownerName.invalid) {
      return;
    }
    this.inviting.set(true);
    this.api.inviteOwner(this.tenantId(), this.ownerName.value.trim()).subscribe({
      next: (r) => {
        this.inviting.set(false);
        this.inviteSubmitted.set(false);
        this.ownerName.reset('');
        this.inviteResult.set({ delivery: r.invitation.deliveryStatus, expiresAt: r.invitation.expiresAt });
        this.reload();
      },
      error: (e: unknown) => {
        this.inviting.set(false);
        const problem = toApiProblem(e);
        const v = describeProblem(problem);
        this.inviteBanner.set({ heading: v.heading, message: v.message, traceId: problem.traceId });
      },
    });
  }

  protected deliveryText(status: DeliveryStatus): string {
    return deliveryMessage(status);
  }
}
