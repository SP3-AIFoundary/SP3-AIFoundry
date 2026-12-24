import { ChangeDetectionStrategy, Component, DestroyRef, inject, input, output, signal } from '@angular/core';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { AccessApi } from './access.api';
import { TenantMember } from './access.models';

const SEARCH_DELAY_MILLIS = 300;

/** Search the people of the organisation and pick one. Needs TENANT_USER_READ; shows the server's refusal otherwise. */
@Component({
  selector: 'app-member-picker',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="field">
      <label [attr.for]="inputId()">{{ label() }}</label>
      <input
        #box
        [id]="inputId()"
        type="search"
        maxlength="100"
        autocomplete="off"
        placeholder="Name or e-mail address"
        [value]="q()"
        (input)="onInput(box.value)"
      />
    </div>
    <p class="sr-only" role="status" aria-live="polite">{{ live() }}</p>
    @if (error(); as e) {
      <p class="error-text" role="alert">{{ e }}</p>
    }
    @if (searched() && !error()) {
      @if (visible().length === 0) {
        <p class="muted">No matching people who can still be added.</p>
      } @else {
        <ul class="picker-list">
          @for (m of visible(); track m.userId) {
            <li>
              <span>{{ m.displayName }} <span class="muted">({{ m.email }})</span></span>
              <button type="button" (click)="pick(m)" [attr.aria-label]="'Add ' + m.displayName">Add</button>
            </li>
          }
        </ul>
      }
    }
  `,
})
export class MemberPicker {
  private readonly api = inject(AccessApi);

  readonly inputId = input('member-search');
  readonly label = input('Find a person to add');
  /** User ids that are already chosen and must not be offered again. */
  readonly exclude = input<string[]>([]);
  readonly picked = output<TenantMember>();

  protected readonly q = signal('');
  protected readonly found = signal<TenantMember[]>([]);
  protected readonly searched = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly live = signal('');

  private sub?: Subscription;
  private timer?: ReturnType<typeof setTimeout>;

  constructor() {
    inject(DestroyRef).onDestroy(() => {
      this.sub?.unsubscribe();
      clearTimeout(this.timer);
    });
  }

  protected visible(): TenantMember[] {
    const skip = new Set(this.exclude());
    return this.found().filter((m) => !skip.has(m.userId));
  }

  protected onInput(value: string): void {
    this.q.set(value);
    clearTimeout(this.timer);
    if (!value.trim()) {
      this.sub?.unsubscribe();
      this.found.set([]);
      this.searched.set(false);
      this.error.set(null);
      return;
    }
    this.timer = setTimeout(() => this.search(), SEARCH_DELAY_MILLIS);
  }

  private search(): void {
    this.sub?.unsubscribe();
    this.sub = this.api.searchMembers(this.q()).subscribe({
      next: (p) => {
        this.found.set(p.items);
        this.error.set(null);
        this.searched.set(true);
        this.live.set(`${this.visible().length} people found`);
      },
      error: (e: unknown) => {
        const p: ApiProblem = toApiProblem(e);
        this.error.set(describeProblem(p).message);
        this.searched.set(true);
      },
    });
  }

  protected pick(m: TenantMember): void {
    this.picked.emit(m);
    this.live.set(`${m.displayName} added`);
  }
}
