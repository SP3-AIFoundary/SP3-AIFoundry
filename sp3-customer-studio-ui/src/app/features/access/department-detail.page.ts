import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, ElementRef, computed, effect, inject, input, signal, untracked, viewChild } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { ProblemView, describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { NoticeService } from '../../shared/notice.service';
import { StateMessage } from '../../shared/state-message';
import { AccessApi } from './access.api';
import { DepartmentDetail, DepartmentMember, TenantMember } from './access.models';
import { MAX_DEPARTMENT_MEMBERS, accessProblemView, fieldMessage } from './access.text';
import { MemberPicker } from './member-picker';

type Phase = 'loading' | 'ready' | 'error';
type Banner = ProblemView & { traceId: string | null; stale: boolean };

/** One department: rename, choose its members, delete. Changes use If-Match, so a stale page is told to reload. */
@Component({
  selector: 'app-department-detail-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, RouterLink, StateMessage, MemberPicker],
  templateUrl: './department-detail.page.html',
})
export class DepartmentDetailPage {
  private readonly api = inject(AccessApi);
  private readonly router = inject(Router);
  private readonly notice = inject(NoticeService);
  private readonly session = inject(SessionService);

  readonly departmentId = input.required<string>({ alias: 'id' });

  protected readonly maxMembers = MAX_DEPARTMENT_MEMBERS;
  protected readonly canManage = computed(() => this.session.has('TENANT_USER_MANAGE'));
  protected readonly phase = signal<Phase>('loading');
  protected readonly detail = signal<DepartmentDetail | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });

  protected readonly name = signal('');
  protected readonly description = signal('');
  protected readonly members = signal<DepartmentMember[]>([]);
  protected readonly memberIds = computed(() => this.members().map((m) => m.userId));
  protected readonly membersChanged = computed(() => {
    const saved = (this.detail()?.members ?? []).map((m) => m.userId).sort();
    const now = [...this.memberIds()].sort();
    return saved.length !== now.length || saved.some((id, i) => id !== now[i]);
  });
  protected readonly detailsChanged = computed(() => {
    const d = this.detail()?.department;
    return !!d && (this.name().trim() !== d.name || (this.description().trim() || null) !== d.description);
  });

  protected readonly working = signal(false);
  protected readonly banner = signal<Banner | null>(null);
  protected readonly nameError = computed(() => fieldMessage(this.lastProblem(), 'name'));
  protected readonly membersError = computed(() => fieldMessage(this.lastProblem(), 'userIds'));
  private readonly lastProblem = signal<ApiProblem | null>(null);

  private readonly dialog = viewChild<ElementRef<HTMLDialogElement>>('deleteDialog');
  protected readonly dialogBanner = signal<Banner | null>(null);

  private sub?: Subscription;

  constructor() {
    effect(() => {
      const id = this.departmentId();
      untracked(() => this.fetch(id));
    });
    inject(DestroyRef).onDestroy(() => this.sub?.unsubscribe());
  }

  protected reload(): void {
    this.fetch(this.departmentId());
  }

  private fetch(id: string): void {
    this.sub?.unsubscribe();
    this.phase.set('loading');
    this.problem.set(null);
    this.banner.set(null);
    this.sub = this.api.getDepartment(id).subscribe({
      next: (d) => {
        this.apply(d);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  private apply(d: DepartmentDetail): void {
    this.detail.set(d);
    this.name.set(d.department.name);
    this.description.set(d.department.description ?? '');
    this.members.set(d.members);
    this.lastProblem.set(null);
  }

  // ---- details ----------------------------------------------------------------------------------------------------

  protected saveDetails(): void {
    const d = this.detail()?.department;
    if (!d) return;
    this.begin();
    this.api.updateDepartment(d.departmentId, d.version, this.name().trim(), this.description().trim() || null).subscribe({
      next: (r) => this.done(r, 'Department saved.'),
      error: (e: unknown) => this.fail(e),
    });
  }

  // ---- members ----------------------------------------------------------------------------------------------------

  protected addMember(m: TenantMember): void {
    if (this.members().some((x) => x.userId === m.userId)) return;
    this.members.update((list) => [...list, { userId: m.userId, email: m.email, displayName: m.displayName, status: m.status }]);
  }

  protected removeMember(id: string): void {
    this.members.update((list) => list.filter((m) => m.userId !== id));
  }

  protected discardMembers(): void {
    this.members.set(this.detail()?.members ?? []);
  }

  protected saveMembers(): void {
    const d = this.detail()?.department;
    if (!d) return;
    this.begin();
    this.api.setMembers(d.departmentId, d.version, this.memberIds()).subscribe({
      next: (r) => this.done(r, 'Members saved. The change applies to the next question asked.'),
      error: (e: unknown) => this.fail(e),
    });
  }

  private begin(): void {
    this.banner.set(null);
    this.lastProblem.set(null);
    this.working.set(true);
  }

  private done(r: DepartmentDetail, text: string): void {
    this.working.set(false);
    this.apply(r);
    this.notice.show('success', text);
  }

  private fail(e: unknown): void {
    this.working.set(false);
    const p = toApiProblem(e);
    this.lastProblem.set(p);
    this.banner.set({ ...accessProblemView(p), traceId: p.traceId });
  }

  // ---- delete -----------------------------------------------------------------------------------------------------

  protected openDelete(): void {
    this.dialogBanner.set(null);
    this.dialog()?.nativeElement.showModal();
  }

  protected cancelDelete(): void {
    this.dialog()?.nativeElement.close();
  }

  protected confirmDelete(): void {
    const d = this.detail()?.department;
    if (!d) return;
    this.dialogBanner.set(null);
    this.working.set(true);
    this.api.deleteDepartment(d.departmentId, d.version).subscribe({
      next: () => {
        this.working.set(false);
        this.dialog()?.nativeElement.close();
        this.notice.show('success', 'Department deleted.');
        void this.router.navigate(['/departments']);
      },
      error: (e: unknown) => {
        this.working.set(false);
        const p = toApiProblem(e);
        this.dialogBanner.set({ ...accessProblemView(p), traceId: p.traceId });
      },
    });
  }

  protected reloadAfterConflict(): void {
    this.dialog()?.nativeElement.close();
    this.reload();
  }
}
