import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { validationMessage } from '../../shared/form-messages';
import { StateMessage } from '../../shared/state-message';
import { Page } from '../tenants/tenant.models';
import { EMAIL_PATTERN, LIMITS, notBlank } from '../tenants/tenant.validation';
import { IdentityAdminApi } from './identity.api';
import { AccountStatus, DeliveryStatus, PlatformUser } from './identity.models';
import { ACCOUNT_STATUSES, ACCOUNT_STATUS_LABEL, deliveryMessage, rolesText } from './identity.text';

const PAGE_SIZE = 20;
type Phase = 'loading' | 'ready' | 'error';
type Banner = { heading: string; message: string; traceId: string | null };
type PendingAction = { userId: string; action: 'DEACTIVATE' | 'REACTIVATE' };

/** Platform operators: list, invite, deactivate / reactivate and re-invite. The server enforces every permission. */
@Component({
  selector: 'app-platform-users-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, ReactiveFormsModule, StateMessage],
  templateUrl: './platform-users.page.html',
})
export class PlatformUsersPage {
  private readonly api = inject(IdentityAdminApi);
  private readonly session = inject(SessionService);
  private readonly fb = inject(NonNullableFormBuilder);

  protected readonly statuses = ACCOUNT_STATUSES;
  protected readonly statusLabel = ACCOUNT_STATUS_LABEL;
  protected readonly rolesText = rolesText;
  protected readonly canManage = computed(() => this.session.has('PLATFORM_USER_MANAGE'));
  protected readonly ownId = computed(() => this.session.user()?.userId ?? null);

  protected readonly phase = signal<Phase>('loading');
  protected readonly data = signal<Page<PlatformUser> | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });
  protected readonly page = signal(0);
  protected readonly status = signal<AccountStatus | ''>('');
  protected readonly query = signal('');

  protected readonly pending = signal<PendingAction | null>(null);
  protected readonly busyId = signal<string | null>(null);
  protected readonly actionBanner = signal<Banner | null>(null);
  protected readonly result = signal<{ text: string; delivery: DeliveryStatus | null; expiresAt: string | null } | null>(null);

  protected readonly form = this.fb.group({
    email: this.fb.control('', [Validators.required, notBlank, Validators.maxLength(LIMITS.emailMax), Validators.pattern(EMAIL_PATTERN)]),
    displayName: this.fb.control('', [Validators.required, notBlank, Validators.maxLength(200)]),
  });
  protected readonly submitted = signal(false);
  protected readonly inviting = signal(false);
  protected readonly inviteBanner = signal<Banner | null>(null);

  private sub?: Subscription;

  constructor() {
    this.load();
  }

  protected fieldError(name: 'email' | 'displayName'): string | null {
    const c = this.form.controls[name];
    return c.invalid && (c.touched || this.submitted()) ? validationMessage(c) : null;
  }

  protected load(): void {
    this.sub?.unsubscribe();
    this.phase.set('loading');
    this.problem.set(null);
    this.sub = this.api
      .platformUsers({ page: this.page(), size: PAGE_SIZE, status: this.status() || undefined, q: this.query() })
      .subscribe({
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

  protected applyFilters(q: string, status: string): void {
    this.query.set(q.trim());
    this.status.set((ACCOUNT_STATUSES as readonly string[]).includes(status) ? (status as AccountStatus) : '');
    this.page.set(0);
    this.load();
  }

  protected clearFilters(): void {
    this.applyFilters('', '');
  }

  protected filtersActive(): boolean {
    return this.query() !== '' || this.status() !== '';
  }

  protected goTo(page: number): void {
    this.page.set(page);
    this.load();
  }

  protected isOwnRow(u: PlatformUser): boolean {
    return u.userId === this.ownId();
  }

  protected invite(): void {
    this.submitted.set(true);
    this.inviteBanner.set(null);
    this.result.set(null);
    if (this.form.invalid) {
      return;
    }
    const { email, displayName } = this.form.getRawValue();
    this.inviting.set(true);
    this.api.invitePlatformUser(email.trim(), displayName.trim()).subscribe({
      next: (r) => {
        this.inviting.set(false);
        this.submitted.set(false);
        this.form.reset({ email: '', displayName: '' });
        this.result.set({ text: 'Invitation created', delivery: r.invitation.deliveryStatus, expiresAt: r.invitation.expiresAt });
        this.load();
      },
      error: (e: unknown) => {
        this.inviting.set(false);
        this.inviteBanner.set(this.banner(toApiProblem(e)));
      },
    });
  }

  protected ask(u: PlatformUser, action: PendingAction['action']): void {
    this.actionBanner.set(null);
    this.pending.set({ userId: u.userId, action });
  }

  protected cancel(): void {
    this.pending.set(null);
  }

  protected isPending(u: PlatformUser, action: PendingAction['action']): boolean {
    const p = this.pending();
    return p?.userId === u.userId && p.action === action;
  }

  protected confirm(u: PlatformUser): void {
    const p = this.pending();
    if (!p || p.userId !== u.userId) return;
    this.busyId.set(u.userId);
    this.actionBanner.set(null);
    this.result.set(null);
    this.api.setPlatformUserStatus(u.userId, p.action === 'DEACTIVATE' ? 'DEACTIVATED' : 'ACTIVE').subscribe({
      next: () => {
        this.busyId.set(null);
        this.pending.set(null);
        this.result.set({
          text: p.action === 'DEACTIVATE' ? `${u.displayName} was deactivated and signed out.` : `${u.displayName} was reactivated.`,
          delivery: null,
          expiresAt: null,
        });
        this.load();
      },
      error: (e: unknown) => {
        this.busyId.set(null);
        this.pending.set(null);
        this.actionBanner.set(this.banner(toApiProblem(e)));
      },
    });
  }

  protected reinvite(u: PlatformUser): void {
    this.busyId.set(u.userId);
    this.actionBanner.set(null);
    this.result.set(null);
    this.api.reinvitePlatformUser(u.userId).subscribe({
      next: (r) => {
        this.busyId.set(null);
        this.result.set({ text: 'Invitation sent again', delivery: r.invitation.deliveryStatus, expiresAt: r.invitation.expiresAt });
        this.load();
      },
      error: (e: unknown) => {
        this.busyId.set(null);
        this.actionBanner.set(this.banner(toApiProblem(e)));
      },
    });
  }

  protected deliveryText(status: DeliveryStatus): string {
    return deliveryMessage(status);
  }

  private banner(problem: ApiProblem): Banner {
    const v = describeProblem(problem);
    return { heading: v.heading, message: v.message, traceId: problem.traceId };
  }
}
