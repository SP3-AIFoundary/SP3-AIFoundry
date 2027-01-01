import { DatePipe } from '@angular/common';
import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  Injector,
  afterNextRender,
  computed,
  effect,
  inject,
  input,
  signal,
  untracked,
  viewChild,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { ProblemView, describeProblem } from '../../core/api/problem-view';
import { validationMessage } from '../../shared/form-messages';
import { NoticeService } from '../../shared/notice.service';
import { StateMessage } from '../../shared/state-message';
import { StatusBadge } from '../../shared/status-badge';
import { TenantUsersPanel } from '../identity/tenant-users.panel';
import { TenantModelsPanel } from '../models/tenant-models.panel';
import { TenantGovernancePanel } from '../audit/tenant-governance.panel';
import { TenantSubscriptionPanel } from '../subscription/tenant-subscription.panel';
import { Tenant, TenantStatus, UpdateTenantBody } from './tenant.models';
import { STATUS_LABEL, reasonRequired, transitionDescription, transitionLabel } from './tenant.status';
import { TenantApi } from './tenant.api';
import { EMAIL_PATTERN, LIMITS, notBlank } from './tenant.validation';

type Phase = 'loading' | 'ready' | 'error';
type EditField = 'name' | 'ownerContactEmail' | 'description';
const EDIT_FIELDS: readonly EditField[] = ['name', 'ownerContactEmail', 'description'];

/** Conflicts after which the page's data is out of date and the user should reload before retrying. */
const STALE_CODES = ['TENANT_VERSION_CONFLICT', 'TENANT_CLOSED', 'INVALID_TENANT_TRANSITION'];

interface Banner {
  view: ProblemView;
  traceId: string | null;
  stale: boolean;
}

function toBanner(problem: ApiProblem): Banner {
  return { view: describeProblem(problem), traceId: problem.traceId, stale: STALE_CODES.includes(problem.code) };
}

@Component({
  selector: 'app-tenant-detail-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, ReactiveFormsModule, RouterLink, StateMessage, StatusBadge, TenantGovernancePanel, TenantModelsPanel, TenantSubscriptionPanel, TenantUsersPanel],
  templateUrl: './tenant-detail.page.html',
})
export class TenantDetailPage {
  /** Route parameter ":id" (bound through withComponentInputBinding). */
  readonly tenantId = input.required<string>({ alias: 'id' });

  private readonly api = inject(TenantApi);
  private readonly notice = inject(NoticeService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly injector = inject(Injector);
  private readonly fb = inject(NonNullableFormBuilder);

  protected readonly limits = LIMITS;
  protected readonly statusLabel = STATUS_LABEL;
  protected readonly transitionLabel = transitionLabel;
  protected readonly transitionDescription = transitionDescription;
  protected readonly reasonRequired = reasonRequired;

  protected readonly phase = signal<Phase>('loading');
  protected readonly tenant = signal<Tenant | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });
  protected readonly isClosed = computed(() => this.tenant()?.status === 'CLOSED');

  // ---- edit details ----
  protected readonly form = this.fb.group({
    name: ['', [Validators.required, notBlank, Validators.maxLength(LIMITS.nameMax)]],
    ownerContactEmail: [
      '',
      [Validators.required, Validators.maxLength(LIMITS.emailMax), Validators.pattern(EMAIL_PATTERN)],
    ],
    description: ['', [Validators.maxLength(LIMITS.descriptionMax)]],
  });
  protected readonly saving = signal(false);
  protected readonly editSubmitted = signal(false);
  protected readonly editServerErrors = signal<Partial<Record<EditField, string>>>({});
  protected readonly editBanner = signal<Banner | null>(null);

  // ---- status change dialog ----
  private readonly dialog = viewChild<ElementRef<HTMLDialogElement>>('statusDialog');
  protected readonly pending = signal<TenantStatus | null>(null);
  protected readonly reason = this.fb.control('', [Validators.maxLength(LIMITS.reasonMax)]);
  protected readonly reasonError = signal<string | null>(null);
  protected readonly statusBanner = signal<Banner | null>(null);
  protected readonly statusSubmitting = signal(false);

  private sub?: Subscription;

  constructor() {
    effect(() => {
      const id = this.tenantId();
      untracked(() => this.load(id));
    });
    for (const name of EDIT_FIELDS) {
      this.form.controls[name].valueChanges.pipe(takeUntilDestroyed()).subscribe(() => {
        if (this.editServerErrors()[name]) {
          this.editServerErrors.update((e) => ({ ...e, [name]: undefined }));
        }
      });
    }
  }

  protected reload(): void {
    this.load(this.tenantId());
  }

  private load(id: string): void {
    this.sub?.unsubscribe();
    this.phase.set('loading');
    this.problem.set(null);
    this.sub = this.api.get(id).subscribe({
      next: (t) => {
        this.setTenant(t);
        this.editBanner.set(null);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  private setTenant(t: Tenant): void {
    this.tenant.set(t);
    this.form.reset({ name: t.name, ownerContactEmail: t.ownerContactEmail, description: t.description ?? '' });
    if (t.status === 'CLOSED') {
      this.form.disable({ emitEvent: false });
    } else {
      this.form.enable({ emitEvent: false });
    }
    this.editSubmitted.set(false);
    this.editServerErrors.set({});
  }

  protected editError(name: EditField): string | null {
    const server = this.editServerErrors()[name];
    if (server) return server;
    const control = this.form.controls[name];
    if (control.invalid && (control.touched || this.editSubmitted())) {
      return validationMessage(control, name === 'ownerContactEmail' ? 'Enter a valid e-mail address.' : undefined);
    }
    return null;
  }

  protected save(): void {
    const t = this.tenant();
    if (!t || t.status === 'CLOSED') return;
    this.editSubmitted.set(true);
    this.editBanner.set(null);
    if (this.form.invalid) {
      this.focusFirstInvalid();
      return;
    }
    const v = this.form.getRawValue();
    const body: UpdateTenantBody = {};
    if (v.name.trim() !== t.name) body.name = v.name.trim();
    if (v.ownerContactEmail.trim().toLowerCase() !== t.ownerContactEmail) body.ownerContactEmail = v.ownerContactEmail.trim();
    if (v.description.trim() !== (t.description ?? '')) body.description = v.description.trim();
    if (Object.keys(body).length === 0) {
      this.notice.show('success', 'There are no changes to save.');
      return;
    }
    this.saving.set(true);
    this.api.update(t.tenantId, t.version, body).subscribe({
      next: (updated) => {
        this.saving.set(false);
        this.setTenant(updated);
        this.notice.show('success', 'Tenant details were saved.');
      },
      error: (e: unknown) => {
        this.saving.set(false);
        this.handleEditError(toApiProblem(e));
      },
    });
  }

  private handleEditError(problem: ApiProblem): void {
    const fieldErrors: Partial<Record<EditField, string>> = {};
    let unmapped = true;
    if (problem.kind === 'validation' && problem.details.length > 0) {
      unmapped = false;
      for (const d of problem.details) {
        if (EDIT_FIELDS.includes(d.field as EditField)) {
          fieldErrors[d.field as EditField] ??= d.message;
        } else {
          unmapped = true;
        }
      }
    }
    this.editServerErrors.set(fieldErrors);
    if (unmapped) {
      this.editBanner.set(toBanner(problem));
    }
    this.focusFirstInvalid();
  }

  private focusFirstInvalid(): void {
    afterNextRender(
      () => {
        const target =
          this.host.nativeElement.querySelector<HTMLElement>('form [aria-invalid="true"]') ??
          this.host.nativeElement.querySelector<HTMLElement>('.banner');
        target?.focus();
      },
      { injector: this.injector },
    );
  }

  // ---- status change ----

  protected openStatus(target: TenantStatus): void {
    this.pending.set(target);
    this.reason.reset('');
    this.reasonError.set(null);
    this.statusBanner.set(null);
    this.dialog()?.nativeElement.showModal();
  }

  protected cancelStatus(): void {
    this.dialog()?.nativeElement.close();
  }

  /** Fired for Cancel, Escape and after a successful change alike. */
  protected onDialogClosed(): void {
    this.pending.set(null);
  }

  protected confirmStatus(): void {
    const t = this.tenant();
    const target = this.pending();
    if (!t || !target) return;
    const reason = this.reason.value.trim();
    if (reasonRequired(target) && !reason) {
      this.reasonError.set('A reason is required for this change.');
      return;
    }
    if (this.reason.invalid) {
      this.reasonError.set(`The reason must be at most ${LIMITS.reasonMax} characters.`);
      return;
    }
    this.reasonError.set(null);
    this.statusBanner.set(null);
    this.statusSubmitting.set(true);
    this.api
      .changeStatus(t.tenantId, t.version, { status: target, ...(reason ? { reason } : {}) })
      .subscribe({
        next: (updated) => {
          this.statusSubmitting.set(false);
          this.setTenant(updated);
          this.notice.show('success', `Tenant status changed to ${STATUS_LABEL[updated.status]}.`);
          this.dialog()?.nativeElement.close();
        },
        error: (e: unknown) => {
          this.statusSubmitting.set(false);
          const p = toApiProblem(e);
          const reasonIssue = p.details.find((d) => d.field === 'reason');
          if (reasonIssue) {
            this.reasonError.set(reasonIssue.message);
          } else {
            this.statusBanner.set(toBanner(p));
          }
        },
      });
  }

  /** After a stale-data conflict: reload the tenant and close the dialog. */
  protected reloadAfterConflict(): void {
    this.dialog()?.nativeElement.close();
    this.reload();
  }
}
