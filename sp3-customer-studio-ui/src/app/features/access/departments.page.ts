import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { NoticeService } from '../../shared/notice.service';
import { StateMessage } from '../../shared/state-message';
import { AccessApi } from './access.api';
import { DepartmentPage } from './access.models';
import { accessProblemView, fieldMessage } from './access.text';

type Phase = 'loading' | 'ready' | 'error';
const PAGE_SIZE = 20;
const SEARCH_DELAY_MILLIS = 300;

/** Departments of the organisation (EPIC-07): groups of people that documents can be restricted to. */
@Component({
  selector: 'app-departments-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, RouterLink, StateMessage],
  templateUrl: './departments.page.html',
})
export class DepartmentsPage {
  private readonly api = inject(AccessApi);
  private readonly router = inject(Router);
  private readonly notice = inject(NoticeService);
  private readonly session = inject(SessionService);

  protected readonly canManage = computed(() => this.session.has('TENANT_USER_MANAGE'));
  protected readonly phase = signal<Phase>('loading');
  protected readonly data = signal<DepartmentPage | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });
  protected readonly q = signal('');
  protected readonly page = signal(0);

  protected readonly name = signal('');
  protected readonly description = signal('');
  protected readonly submitting = signal(false);
  protected readonly createProblem = signal<ApiProblem | null>(null);
  protected readonly createView = computed(() => {
    const p = this.createProblem();
    return p ? accessProblemView(p) : null;
  });
  protected readonly nameError = computed(() => fieldMessage(this.createProblem(), 'name'));
  protected readonly descriptionError = computed(() => fieldMessage(this.createProblem(), 'description'));
  protected readonly nameBlank = signal(false);

  private sub?: Subscription;
  private searchTimer?: ReturnType<typeof setTimeout>;

  constructor() {
    this.load();
    inject(DestroyRef).onDestroy(() => {
      this.sub?.unsubscribe();
      clearTimeout(this.searchTimer);
    });
  }

  protected load(): void {
    this.sub?.unsubscribe();
    this.phase.set('loading');
    this.problem.set(null);
    this.sub = this.api.listDepartments(this.page(), PAGE_SIZE, this.q()).subscribe({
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

  protected onSearch(value: string): void {
    this.q.set(value);
    clearTimeout(this.searchTimer);
    this.searchTimer = setTimeout(() => {
      this.page.set(0);
      this.load();
    }, SEARCH_DELAY_MILLIS);
  }

  protected goToPage(p: number): void {
    this.page.set(p);
    this.load();
  }

  protected rangeText(d: DepartmentPage): string {
    if (d.totalElements === 0) return 'No departments';
    const from = d.page * d.size + 1;
    const to = Math.min(d.totalElements, from + d.items.length - 1);
    return `${from}-${to} of ${d.totalElements}`;
  }

  protected create(): void {
    this.createProblem.set(null);
    this.nameBlank.set(false);
    const name = this.name().trim();
    if (!name) {
      this.nameBlank.set(true);
      return;
    }
    this.submitting.set(true);
    this.api.createDepartment(name, this.description().trim() || null).subscribe({
      next: (d) => {
        this.submitting.set(false);
        this.notice.show('success', 'Department created. Add its members next.');
        void this.router.navigate(['/departments', d.department.departmentId]);
      },
      error: (e: unknown) => {
        this.submitting.set(false);
        this.createProblem.set(toApiProblem(e));
      },
    });
  }
}
