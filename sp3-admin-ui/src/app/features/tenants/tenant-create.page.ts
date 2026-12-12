import { ChangeDetectionStrategy, Component, ElementRef, Injector, afterNextRender, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem, ProblemView } from '../../core/api/problem-view';
import { validationMessage } from '../../shared/form-messages';
import { NoticeService } from '../../shared/notice.service';
import { TenantApi } from './tenant.api';
import { EMAIL_PATTERN, LIMITS, SLUG_PATTERN, notBlank } from './tenant.validation';

type FieldName = 'name' | 'slug' | 'ownerContactEmail' | 'description';
const FIELD_NAMES: readonly FieldName[] = ['name', 'slug', 'ownerContactEmail', 'description'];

const PATTERN_MESSAGES: Partial<Record<FieldName, string>> = {
  slug: 'Use lowercase letters, digits and single hyphens. Do not start or end with a hyphen.',
  ownerContactEmail: 'Enter a valid e-mail address.',
};

@Component({
  selector: 'app-tenant-create-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [ReactiveFormsModule, RouterLink],
  templateUrl: './tenant-create.page.html',
})
export class TenantCreatePage {
  private readonly api = inject(TenantApi);
  private readonly router = inject(Router);
  private readonly notice = inject(NoticeService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly injector = inject(Injector);

  protected readonly limits = LIMITS;
  protected readonly form = inject(NonNullableFormBuilder).group({
    name: ['', [Validators.required, notBlank, Validators.maxLength(LIMITS.nameMax)]],
    slug: [
      '',
      [
        Validators.required,
        Validators.minLength(LIMITS.slugMin),
        Validators.maxLength(LIMITS.slugMax),
        Validators.pattern(SLUG_PATTERN),
      ],
    ],
    ownerContactEmail: [
      '',
      [Validators.required, Validators.maxLength(LIMITS.emailMax), Validators.pattern(EMAIL_PATTERN)],
    ],
    description: ['', [Validators.maxLength(LIMITS.descriptionMax)]],
  });

  protected readonly submitted = signal(false);
  protected readonly submitting = signal(false);
  /** Errors reported by the server for a specific field; cleared as soon as the user edits that field. */
  protected readonly serverErrors = signal<Partial<Record<FieldName, string>>>({});
  protected readonly banner = signal<(ProblemView & { traceId: string | null }) | null>(null);

  constructor() {
    for (const name of FIELD_NAMES) {
      this.form.controls[name].valueChanges.pipe(takeUntilDestroyed()).subscribe(() => {
        if (this.serverErrors()[name]) {
          this.serverErrors.update((e) => ({ ...e, [name]: undefined }));
        }
      });
    }
  }

  /** The message to show under a field, or null. Server errors win; client errors appear once touched or submitted. */
  protected errorFor(name: FieldName): string | null {
    const server = this.serverErrors()[name];
    if (server) return server;
    const control = this.form.controls[name];
    if (control.invalid && (control.touched || this.submitted())) {
      return validationMessage(control, PATTERN_MESSAGES[name]);
    }
    return null;
  }

  protected submit(): void {
    this.submitted.set(true);
    this.banner.set(null);
    if (this.form.invalid) {
      this.focusFirstInvalid();
      return;
    }
    const v = this.form.getRawValue();
    const description = v.description.trim();
    this.submitting.set(true);
    this.api
      .create({
        name: v.name.trim(),
        slug: v.slug.trim(),
        ownerContactEmail: v.ownerContactEmail.trim(),
        ...(description ? { description } : {}),
      })
      .subscribe({
        next: (tenant) => {
          this.notice.show('success', `Tenant "${tenant.name}" was created with status Pending.`);
          void this.router.navigate(['/tenants', tenant.tenantId]);
        },
        error: (e: unknown) => {
          this.submitting.set(false);
          this.handleError(toApiProblem(e));
        },
      });
  }

  private handleError(problem: ApiProblem): void {
    const fieldErrors: Partial<Record<FieldName, string>> = {};
    let unmapped = false;

    if (problem.code === 'TENANT_SLUG_CONFLICT') {
      fieldErrors.slug = 'This slug is already in use. Choose another one.';
    } else if (problem.kind === 'validation' && problem.details.length > 0) {
      for (const d of problem.details) {
        if (FIELD_NAMES.includes(d.field as FieldName)) {
          fieldErrors[d.field as FieldName] ??= d.message;
        } else {
          unmapped = true;
        }
      }
    } else {
      unmapped = true;
    }

    this.serverErrors.set(fieldErrors);
    if (unmapped) {
      this.banner.set({ ...describeProblem(problem), traceId: problem.traceId });
    }
    this.focusFirstInvalid();
  }

  private focusFirstInvalid(): void {
    afterNextRender(
      () => {
        const target =
          this.host.nativeElement.querySelector<HTMLElement>('[aria-invalid="true"]') ??
          this.host.nativeElement.querySelector<HTMLElement>('.banner');
        target?.focus();
      },
      { injector: this.injector },
    );
  }
}
