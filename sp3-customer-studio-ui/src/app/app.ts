import { DOCUMENT } from '@angular/common';
import { ChangeDetectionStrategy, Component, effect, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { filter } from 'rxjs';
import { SessionService } from './core/auth/session.service';
import { QuotaBanner } from './features/subscription/quota-banner';
import { QuotaStatusService } from './features/subscription/quota-status.service';
import { NoticeService } from './shared/notice.service';

@Component({
  selector: 'app-root',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [QuotaBanner, RouterOutlet, RouterLink, RouterLinkActive],
  templateUrl: './app.html',
})
export class App {
  protected readonly notice = inject(NoticeService);
  protected readonly session = inject(SessionService);
  private readonly quota = inject(QuotaStatusService);
  private readonly doc = inject(DOCUMENT);

  constructor() {
    // Move focus to the main region after each navigation so keyboard and screen-reader users land on new content.
    inject(Router)
      .events.pipe(
        filter((e): e is NavigationEnd => e instanceof NavigationEnd),
        takeUntilDestroyed(),
      )
      .subscribe(() => {
        this.doc.getElementById('main')?.focus();
        this.quota.refresh();
      });
    // Forget the plan of the person who signed out so the next person never sees it.
    effect(() => {
      if (!this.session.user()) this.quota.clear();
    });
  }

  protected signOut(): void {
    this.session.signOut().subscribe();
  }
}
