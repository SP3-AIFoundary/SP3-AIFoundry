import { DOCUMENT } from '@angular/common';
import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { filter } from 'rxjs';
import { SessionService } from './core/auth/session.service';
import { NoticeService } from './shared/notice.service';

@Component({
  selector: 'app-root',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterOutlet, RouterLink, RouterLinkActive],
  templateUrl: './app.html',
})
export class App {
  protected readonly notice = inject(NoticeService);
  protected readonly session = inject(SessionService);
  private readonly doc = inject(DOCUMENT);

  constructor() {
    // Move focus to the main region after each navigation so keyboard and screen-reader users land on new content.
    inject(Router)
      .events.pipe(
        filter((e): e is NavigationEnd => e instanceof NavigationEnd),
        takeUntilDestroyed(),
      )
      .subscribe(() => this.doc.getElementById('main')?.focus());
  }

  protected signOut(): void {
    this.session.signOut().subscribe();
  }
}
