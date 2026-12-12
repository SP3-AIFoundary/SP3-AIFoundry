import { Injectable, signal } from '@angular/core';

export interface Notice {
  kind: 'success' | 'error';
  text: string;
}

/** App-wide transient message, shown by the shell in an aria-live region. */
@Injectable({ providedIn: 'root' })
export class NoticeService {
  readonly current = signal<Notice | null>(null);
  private timer: ReturnType<typeof setTimeout> | undefined;

  show(kind: Notice['kind'], text: string): void {
    this.clearTimer();
    this.current.set({ kind, text });
    this.timer = setTimeout(() => this.dismiss(), 8000);
  }

  dismiss(): void {
    this.clearTimer();
    this.current.set(null);
  }

  private clearTimer(): void {
    if (this.timer !== undefined) {
      clearTimeout(this.timer);
      this.timer = undefined;
    }
  }
}
