import { ChangeDetectionStrategy, Component, ElementRef, Injector, afterNextRender, inject, signal } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { safeReturnUrl } from '../../core/auth/return-url';
import { SessionService } from '../../core/auth/session.service';
import { validationMessage } from '../../shared/form-messages';

/** Wording for sign-in failures. Wrong password, unknown account and locked account deliberately read the same. */
export function loginFailureMessage(problem: ApiProblem): string {
  switch (problem.code) {
    case 'INVALID_CREDENTIALS':
      return 'The e-mail or password is incorrect, or the account is temporarily locked.';
    case 'PORTAL_NOT_ALLOWED':
      return 'This application is for customer users. SP3 platform administrators sign in through the platform admin portal.';
    case 'TENANT_SELECTION_REQUIRED':
      return 'Your account belongs to several tenants, and choosing one at sign-in is not supported yet. Ask your administrator.';
    case 'AUTH_NOT_CONFIGURED':
      return 'Sign-in is not configured on this server. Contact the operator of the platform.';
    default:
      return describeProblem(problem).message;
  }
}

@Component({
  selector: 'app-login-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [ReactiveFormsModule],
  templateUrl: './login.page.html',
})
export class LoginPage {
  private readonly session = inject(SessionService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly injector = inject(Injector);

  protected readonly form = inject(NonNullableFormBuilder).group({
    email: ['', [Validators.required, Validators.maxLength(320)]],
    password: ['', [Validators.required, Validators.maxLength(256)]],
  });
  protected readonly submitted = signal(false);
  protected readonly submitting = signal(false);
  protected readonly failure = signal<{ message: string; traceId: string | null } | null>(null);

  protected errorFor(name: 'email' | 'password'): string | null {
    const control = this.form.controls[name];
    return control.invalid && (control.touched || this.submitted()) ? validationMessage(control) : null;
  }

  protected submit(): void {
    this.submitted.set(true);
    this.failure.set(null);
    if (this.form.invalid) {
      this.focusFirstProblem();
      return;
    }
    const { email, password } = this.form.getRawValue();
    this.submitting.set(true);
    this.session.login(email.trim(), password).subscribe({
      next: (user) => {
        this.form.reset();
        const target = user.mustChangePassword
          ? '/change-password'
          : (safeReturnUrl(this.route.snapshot.queryParamMap.get('returnUrl')) ?? '/knowledge-bases');
        void this.router.navigateByUrl(target);
      },
      error: (e: unknown) => {
        const problem = toApiProblem(e);
        this.submitting.set(false);
        this.form.controls.password.reset('');
        this.failure.set({ message: loginFailureMessage(problem), traceId: problem.kind === 'server' ? problem.traceId : null });
        this.focusFirstProblem();
      },
    });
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
