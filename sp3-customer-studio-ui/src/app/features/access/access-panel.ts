import { ChangeDetectionStrategy, Component, DestroyRef, computed, effect, inject, input, output, signal, untracked } from '@angular/core';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { ProblemView, describeProblem } from '../../core/api/problem-view';
import { NoticeService } from '../../shared/notice.service';
import { AccessApi } from './access.api';
import { AccessMode, Department, DocumentAccess, Principal, TenantMember } from './access.models';
import { MAX_PRINCIPALS, MODE_LABEL, accessProblemView } from './access.text';
import { MemberPicker } from './member-picker';

type Phase = 'loading' | 'ready' | 'error';
type Banner = ProblemView & { traceId: string | null; stale: boolean };

/**
 * "Who can see this" on the document page (EPIC-07). Shown to people who manage documents. Open to everyone in the
 * organisation, or restricted to listed people and departments. Owners and admins get no automatic access to restricted
 * documents; they only manage the list.
 */
@Component({
  selector: 'app-access-panel',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [MemberPicker],
  templateUrl: './access-panel.html',
})
export class AccessPanel {
  private readonly api = inject(AccessApi);
  private readonly notice = inject(NoticeService);

  readonly documentId = input.required<string>();
  /** Editing is only offered while the document is active. */
  readonly editable = input<boolean>(true);
  /** Fired after a successful change, so the page reloads the document (its version changed). */
  readonly changed = output<void>();

  protected readonly modeLabel = MODE_LABEL;
  protected readonly maxPrincipals = MAX_PRINCIPALS;
  protected readonly phase = signal<Phase>('loading');
  protected readonly access = signal<DocumentAccess | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });

  protected readonly mode = signal<AccessMode>('TENANT');
  protected readonly principals = signal<Principal[]>([]);
  protected readonly userIds = computed(() => this.principals().filter((p) => p.type === 'USER').map((p) => p.id));
  protected readonly departments = signal<Department[]>([]);
  protected readonly departmentsError = signal<string | null>(null);
  protected readonly chosenDepartment = signal('');
  protected readonly availableDepartments = computed(() => {
    const used = new Set(this.principals().filter((p) => p.type === 'DEPARTMENT').map((p) => p.id));
    return this.departments().filter((d) => !used.has(d.departmentId));
  });

  protected readonly changedFromSaved = computed(() => {
    const a = this.access();
    if (!a) return false;
    if (a.mode !== this.mode()) return true;
    const key = (p: { type: string; id: string }) => `${p.type}:${p.id}`;
    const saved = a.principals.map(key).sort();
    const now = this.principals().map(key).sort();
    return saved.length !== now.length || saved.some((k, i) => k !== now[i]);
  });
  /** Restricted with nobody listed would hide the document from everyone; the server refuses it, so the form says so first. */
  protected readonly emptyRestricted = computed(() => this.mode() === 'RESTRICTED' && this.principals().length === 0);

  protected readonly working = signal(false);
  protected readonly banner = signal<Banner | null>(null);

  private sub?: Subscription;

  constructor() {
    effect(() => {
      const id = this.documentId();
      untracked(() => this.load(id));
    });
    inject(DestroyRef).onDestroy(() => this.sub?.unsubscribe());
  }

  protected reload(): void {
    this.load(this.documentId());
  }

  private load(id: string): void {
    this.sub?.unsubscribe();
    this.phase.set('loading');
    this.problem.set(null);
    this.banner.set(null);
    this.sub = this.api.getAccess(id).subscribe({
      next: (a) => {
        this.apply(a);
        this.phase.set('ready');
        this.loadDepartments();
      },
      error: (e: unknown) => {
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  private apply(a: DocumentAccess): void {
    this.access.set(a);
    this.mode.set(a.mode);
    this.principals.set(a.principals);
  }

  private loadDepartments(): void {
    this.api.listDepartments(0, 100).subscribe({
      next: (p) => {
        this.departments.set(p.items);
        this.departmentsError.set(null);
      },
      error: (e: unknown) => this.departmentsError.set(describeProblem(toApiProblem(e)).message),
    });
  }

  protected setMode(mode: string): void {
    if (mode === 'TENANT' || mode === 'RESTRICTED') this.mode.set(mode);
  }

  protected addUser(m: TenantMember): void {
    if (this.principals().some((p) => p.type === 'USER' && p.id === m.userId)) return;
    this.principals.update((l) => [...l, { type: 'USER', id: m.userId, name: m.displayName, email: m.email }]);
  }

  protected addDepartment(): void {
    const dep = this.departments().find((d) => d.departmentId === this.chosenDepartment());
    if (!dep) return;
    this.principals.update((l) => [...l, { type: 'DEPARTMENT', id: dep.departmentId, name: dep.name, email: null }]);
    this.chosenDepartment.set('');
  }

  protected remove(p: Principal): void {
    this.principals.update((l) => l.filter((x) => !(x.type === p.type && x.id === p.id)));
  }

  protected discard(): void {
    const a = this.access();
    if (a) this.apply(a);
    this.banner.set(null);
  }

  protected save(): void {
    const a = this.access();
    if (!a || this.emptyRestricted()) return;
    this.banner.set(null);
    this.working.set(true);
    // Open documents carry no list; whatever was chosen is dropped when the mode is TENANT.
    const refs = this.mode() === 'TENANT' ? [] : this.principals().map((p) => ({ type: p.type, id: p.id }));
    this.api.setAccess(a.documentId, a.version, this.mode(), refs).subscribe({
      next: (r) => {
        this.working.set(false);
        this.apply(r);
        this.notice.show('success', 'Who can see this document was saved. It applies to the next question asked.');
        this.changed.emit();
      },
      error: (e: unknown) => {
        this.working.set(false);
        const p = toApiProblem(e);
        this.banner.set({ ...accessProblemView(p), traceId: p.traceId });
      },
    });
  }
}
