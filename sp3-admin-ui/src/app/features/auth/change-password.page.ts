import { ChangeDetectionStrategy, Component, ElementRef, Injector, afterNextRender, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { AbstractControl, NonNullableFormBuilder, ReactiveFormsModule, ValidationErrors, Validators } from '@angular/forms';
import { Router } from '@angular/router';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { validationMessage } from '../../shared/form-messages';
import { NoticeService } from '../../shared/notice.service';

type FieldName = 'currentPassword' | 'newPassword' | 'confirm';

/** Cross-field rules, written as group validators so they are unit-testable and shown next to the right field. */
function passwordRules(group: AbstractControl): ValidationErrors | null {
  const current = group.get('currentPassword')?.value as string;
  const next = group.get('newPassword')?.value as string;
  const confirm = group.get('confirm')?.value as string;
  const errors: ValidationErrors = {};
  if (next && current && next === current) errors['sameAsCurrent'] = true;
  if (confirm && next !== confirm) errors['mismatch'] = true;
  return Object.keys(errors).length > 0 ? errors : null;
}

@Component({
  selector: 'app-change-password-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [ReactiveFormsModule],
  templateUrl: './change-password.page.html',
})
export class ChangePasswordPage {
  private readonly session = inject(SessionService);
  private readonly router = inject(Router);
  private readonly notice = inject(NoticeService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly injector = inject(Injector);

  protected readonly mustChange = this.session.user()?.mustChangePassword ?? false;
  protected readonly form = inject(NonNullableFormBuilder).group(
    {
      currentPassword: ['', [Validators.required, Validators.maxLength(256)]],
      newPassword: ['', [Validators.required, Validators.maxLength(256)]],
      confirm: ['', [Validators.required, Validators.maxLength(256)]],
    },
    { validators: passwordRules },
  );
  protected readonly submitted = signal(false);
  protected readonly submitting = signal(false);
  protected readonly serverErrors = signal<Partial<Record<FieldName, string>>>({});
  protected readonly banner = signal<{ heading: string; message: string; traceId: string | null } | null>(null);

  constructor() {
    for (const name of ['currentPassword', 'newPassword'] as const) {
      this.form.controls[name].valueChanges.pipe(takeUntilDestroyed()).subscribe(() => {
        if (this.serverErrors()[name]) {
          this.serverErrors.update((e) => ({ ...e, [name]: undefined }));
        }
      });
    }
  }

  protected errorFor(name: FieldName): string | null {
    const server = this.serverErrors()[name];
    if (server) return server;
    const control = this.form.controls[name];
    const show = control.touched || this.submitted();
    if (control.invalid && show) return validationMessage(control);
    if (show && name === 'newPassword' && this.form.hasError('sameAsCurrent')) {
      return 'The new password must be different from the current one.';
    }
    if (show && name === 'confirm' && this.form.hasError('mismatch')) {
      return 'The passwords do not match.';
    }
    return null;
  }

  protected submit(): void {
    this.submitted.set(true);
    this.banner.set(null);
    if (this.form.invalid) {
      this.focusFirstProblem();
      return;
    }
    const { currentPassword, newPassword } = this.form.getRawValue();
    this.submitting.set(true);
    this.session.changePassword(currentPassword, newPassword).subscribe({
      next: () => {
        this.form.reset();
        this.notice.show('success', 'Your password was changed. Sign in again with the new password.');
        void this.router.navigate(['/login']);
      },
      error: (e: unknown) => {
        this.submitting.set(false);
        this.handleError(toApiProblem(e));
      },
    });
  }

  private handleError(problem: ApiProblem): void {
    const fieldErrors: Partial<Record<FieldName, string>> = {};
    let unmapped = true;
    if (problem.code === 'INVALID_CURRENT_PASSWORD') {
      fieldErrors.currentPassword = 'The current password is incorrect.';
      unmapped = false;
    } else if (problem.kind === 'validation' && problem.details.length > 0) {
      const messages = problem.details.filter((d) => d.field === 'newPassword').map((d) => d.message);
      if (messages.length > 0) {
        fieldErrors.newPassword = messages.join(' ');
        unmapped = false;
      }
    }
    this.serverErrors.set(fieldErrors);
    if (unmapped) {
      const view = describeProblem(problem);
      this.banner.set({ heading: view.heading, message: view.message, traceId: problem.traceId });
    }
    this.focusFirstProblem();
  }

  private focusFirstProblem(): void {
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
