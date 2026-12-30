import { Injectable, computed, inject, signal } from '@angular/core';
import { SessionService } from '../../core/auth/session.service';
import { SubscriptionApi } from './subscription.api';
import { SubscriptionView } from './subscription.models';
import { pressing } from './subscription.text';

/** How long a reading of the plan stays fresh before navigation asks again. */
export const REFRESH_MILLIS = 60_000;

/**
 * The current state of the organisation's plan, for the banner that warns at 80 % and 100 % (decision U-06). Only people with
 * TENANT_SUBSCRIPTION_READ are asked; for everyone else nothing is requested and nothing is shown. Failures are silent here:
 * the banner is a convenience, and the subscription page shows the error.
 */
@Injectable({ providedIn: 'root' })
export class QuotaStatusService {
  private readonly api = inject(SubscriptionApi);
  private readonly session = inject(SessionService);

  readonly view = signal<SubscriptionView | null>(null);
  readonly pressing = computed(() => pressing(this.view()));
  readonly suspended = computed(() => this.view()?.status === 'SUSPENDED');
  readonly visible = computed(() => this.suspended() || this.pressing().length > 0);

  private lastLoaded = Number.NEGATIVE_INFINITY;
  private inFlight = false;

  /** Asks again unless the last answer is recent. Call it after sign-in and on navigation. */
  refresh(now: number = Date.now(), force = false): void {
    if (!this.session.has('TENANT_SUBSCRIPTION_READ')) {
      this.view.set(null);
      return;
    }
    if (this.inFlight || (!force && now - this.lastLoaded < REFRESH_MILLIS)) return;
    this.inFlight = true;
    this.api.subscription().subscribe({
      next: (v) => {
        this.view.set(v);
        this.lastLoaded = now;
        this.inFlight = false;
      },
      error: () => {
        this.inFlight = false;
      },
    });
  }

  clear(): void {
    this.view.set(null);
    this.lastLoaded = Number.NEGATIVE_INFINITY;
  }
}
