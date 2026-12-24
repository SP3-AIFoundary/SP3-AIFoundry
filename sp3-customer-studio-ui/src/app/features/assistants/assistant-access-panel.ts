import { ChangeDetectionStrategy, Component, computed, effect, inject, input, output, signal, untracked } from '@angular/core';
import { Subscription, forkJoin } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { NoticeService } from '../../shared/notice.service';
import { AccessApi } from '../access/access.api';
import { Department } from '../access/access.models';
import { AssistantApi } from './assistant.api';
import { AccessMode, AssistantAccess, RoleOption } from './assistant.models';
import { ACCESS_LABEL, assistantProblemView, fieldMessage } from './assistant.text';

type Phase = 'loading' | 'ready' | 'error';

const keyOf = (type: string, id: string): string => `${type}:${id}`;

/** Who may use the assistant. Takes effect at once and does not create a version. */
@Component({
  selector: 'app-assistant-access-panel',
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './assistant-access-panel.html',
})
export class AssistantAccessPanel {
  private readonly api = inject(AssistantApi);
  private readonly accessApi = inject(AccessApi);
  private readonly notice = inject(NoticeService);

  readonly assistantId = input.required<string>();
  /** Changes whenever the assistant changed elsewhere, so the list is read again. */
  readonly assistantVersion = input.required<number>();
  readonly editable = input<boolean>(true);
  readonly changed = output<void>();

  protected readonly modeLabel = ACCESS_LABEL;
  protected readonly phase = signal<Phase>('loading');
  protected readonly loadProblem = signal<ApiProblem | null>(null);
  protected readonly loadView = computed(() => {
    const p = this.loadProblem();
    return p ? describeProblem(p) : null;
  });
  protected readonly roles = signal<RoleOption[]>([]);
  protected readonly departments = signal<Department[]>([]);
  protected readonly current = signal<AssistantAccess | null>(null);

  protected readonly mode = signal<AccessMode>('ALL');
  protected readonly chosen = signal<string[]>([]);
  protected readonly saving = signal(false);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly banner = computed(() => {
    const p = this.problem();
    if (!p) return null;
    if (p.code === 'VALIDATION_FAILED' && p.details.length > 0) return null;
    return assistantProblemView(p);
  });
  protected readonly principalsError = computed(() => fieldMessage(this.problem(), 'principals'));
  protected readonly localError = signal<string | null>(null);

  protected readonly dirty = computed(() => {
    const c = this.current();
    if (!c) return false;
    const saved = c.principals.map((p) => keyOf(p.type, p.id)).sort();
    const now = [...this.chosen()].sort();
    return c.mode !== this.mode() || saved.length !== now.length || saved.some((k, i) => k !== now[i]);
  });

  private sub?: Subscription;
  private lastKey = '';

  constructor() {
    effect(() => {
      const key = `${this.assistantId()}:${this.assistantVersion()}`;
      untracked(() => {
        if (key === this.lastKey) return;
        this.lastKey = key;
        this.load();
      });
    });
  }

  protected load(): void {
    this.sub?.unsubscribe();
    this.phase.set('loading');
    this.loadProblem.set(null);
    this.sub = forkJoin({
      access: this.api.getAccess(this.assistantId()),
      roles: this.api.accessOptions(),
      departments: this.accessApi.listDepartments(0, 100),
    }).subscribe({
      next: (r) => {
        this.roles.set(r.roles);
        this.departments.set(r.departments.items);
        this.apply(r.access);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.loadProblem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  private apply(a: AssistantAccess): void {
    this.current.set(a);
    this.mode.set(a.mode);
    this.chosen.set(a.principals.map((p) => keyOf(p.type, p.id)));
    this.problem.set(null);
    this.localError.set(null);
  }

  protected setMode(value: string): void {
    if (value === 'ALL' || value === 'RESTRICTED') {
      this.mode.set(value);
      this.localError.set(null);
    }
  }

  protected isChosen(type: 'ROLE' | 'DEPARTMENT', id: string): boolean {
    return this.chosen().includes(keyOf(type, id));
  }

  protected toggle(type: 'ROLE' | 'DEPARTMENT', id: string, on: boolean): void {
    const k = keyOf(type, id);
    this.localError.set(null);
    this.chosen.update((l) => (on ? (l.includes(k) ? l : [...l, k]) : l.filter((x) => x !== k)));
  }

  protected discard(): void {
    const c = this.current();
    if (c) this.apply(c);
  }

  protected save(): void {
    const c = this.current();
    if (!c || this.saving() || !this.editable()) return;
    const principals = this.mode() === 'ALL' ? [] : this.chosen().map((k) => {
      const i = k.indexOf(':');
      return { type: k.slice(0, i) as 'ROLE' | 'DEPARTMENT', id: k.slice(i + 1) };
    });
    if (this.mode() === 'RESTRICTED' && principals.length === 0) {
      this.localError.set('Choose at least one role or department, or open the assistant to everyone.');
      return;
    }
    if (principals.length > 50) {
      this.localError.set('At most 50 roles and departments can be listed.');
      return;
    }
    this.saving.set(true);
    this.problem.set(null);
    this.api.setAccess(this.assistantId(), c.version, this.mode(), principals).subscribe({
      next: (updated) => {
        this.saving.set(false);
        this.apply(updated);
        this.notice.show('success', 'Who may use this assistant was updated. It takes effect at once.');
        this.changed.emit();
      },
      error: (e: unknown) => {
        this.saving.set(false);
        this.problem.set(toApiProblem(e));
      },
    });
  }
}
