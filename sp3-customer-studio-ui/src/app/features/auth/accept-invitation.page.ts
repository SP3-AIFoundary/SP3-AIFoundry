import { ChangeDetectionStrategy, Component, ElementRef, Injector, afterNextRender, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { AbstractControl, NonNullableFormBuilder, ReactiveFormsModule, ValidationErrors, Validators } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { InvitationApi } from '../../core/auth/invitation.api';
import { validationMessage } from '../../shared/form-messages';
import { NoticeService } from '../../shared/notice.service';
import { StateMessage } from '../../shared/state-message';

function passwordsMatch(group: AbstractControl): ValidationErrors | null {
  const password = group.get('password')?.value as string;
  const confirm = group.get('confirm')?.value as string;
  return confirm && password !== confirm ? { mismatch: true } : null;
}

/**
 * Public page opened from an invitation link. The link carries the invitation token in the query string; it is copied
 * into memory and removed from the address bar at once so it does not stay in the history or leak through a Referer header.
 */
@Component({
  selector: 'app-accept-invitation-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [ReactiveFormsModule, RouterLink, StateMessage],
  templateUrl: './accept-invitation.page.html',
})
export class AcceptInvitationPage {
  private readonly api = inject(InvitationApi);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly notice = inject(NoticeService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly injector = inject(Injector);

  private readonly token = signal((this.route.snapshot.queryParamMap.get('token') ?? '').trim());
  /** Set when the server says the invitation is unusable, or when the link carried no token. */
  protected readonly invalid = signal(this.token() === '');

  protected readonly form = inject(NonNullableFormBuilder).group(
    {
      password: ['', [Validators.required, Validators.maxLength(256)]],
      confirm: ['', [Validators.required, Validators.maxLength(256)]],
    },
    { validators: passwordsMatch },
  );
  protected readonly submitted = signal(false);
  protected readonly submitting = signal(false);
  protected readonly passwordError = signal<string | null>(null);
  protected readonly banner = signal<{ heading: string; message: string; traceId: string | null } | null>(null);

  constructor() {
    if (this.token() !== '') {
      void this.router.navigate([], {
        relativeTo: this.route,
        queryParams: { token: null },
        queryParamsHandling: 'merge',
        replaceUrl: true,
      });
    }
    this.form.controls.password.valueChanges.pipe(takeUntilDestroyed()).subscribe(() => this.passwordError.set(null));
  }

  protected errorFor(name: 'password' | 'confirm'): string | null {
    if (name === 'password' && this.passwordError()) return this.passwordError();
    const control = this.form.controls[name];
    const show = control.touched || this.submitted();
    if (control.invalid && show) return validationMessage(control);
    if (show && name === 'confirm' && this.form.hasError('mismatch')) return 'The passwords do not match.';
    return null;
  }

  protected submit(): void {
    this.submitted.set(true);
    this.banner.set(null);
    if (this.form.invalid) {
      this.focusFirstProblem();
      return;
    }
    this.submitting.set(true);
    this.api.accept(this.token(), this.form.controls.password.value).subscribe({
      next: () => {
        this.form.reset();
        this.notice.show('success', 'Your account is ready. You can sign in now.');
        void this.router.navigate(['/login']);
      },
      error: (e: unknown) => {
        this.submitting.set(false);
        this.handleError(toApiProblem(e));
      },
    });
  }

  private handleError(problem: ApiProblem): void {
    if (problem.code === 'INVITATION_INVALID') {
      this.invalid.set(true);
      return;
    }
    const messages = problem.details.filter((d) => d.field === 'password').map((d) => d.message);
    if (problem.kind === 'validation' && messages.length > 0) {
      this.passwordError.set(messages.join(' '));
    } else {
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
