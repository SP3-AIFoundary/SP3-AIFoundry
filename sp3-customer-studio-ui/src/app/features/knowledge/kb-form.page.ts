import { ChangeDetectionStrategy, Component, ElementRef, Injector, afterNextRender, computed, effect, inject, input, signal, untracked } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { ProblemView, describeProblem } from '../../core/api/problem-view';
import { StateMessage } from '../../shared/state-message';
import { validationMessage } from '../../shared/form-messages';
import { NoticeService } from '../../shared/notice.service';
import { KnowledgeApi } from './knowledge.api';
import { KnowledgeBase } from './knowledge.models';
import { KB_LIMITS, NAME_CONFLICT_MESSAGE, kbProblemView, noControlCharacters, notBlank } from './knowledge.text';

type FieldName = 'name' | 'description';
const FIELD_NAMES: readonly FieldName[] = ['name', 'description'];
type Phase = 'loading' | 'ready' | 'error';
type Banner = ProblemView & { traceId: string | null; stale: boolean };

/** One page for both creating (/knowledge-bases/new) and editing (/knowledge-bases/:id/edit). */
@Component({
  selector: 'app-kb-form-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [ReactiveFormsModule, RouterLink, StateMessage],
  templateUrl: './kb-form.page.html',
})
export class KbFormPage {
  private readonly api = inject(KnowledgeApi);
  private readonly router = inject(Router);
  private readonly notice = inject(NoticeService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly injector = inject(Injector);

  /** Present when editing (route parameter), absent when creating. */
  readonly id = input<string | undefined>(undefined);

  protected readonly limits = KB_LIMITS;
  protected readonly editing = computed(() => this.id() !== undefined);
  protected readonly form = inject(NonNullableFormBuilder).group({
    name: ['', [Validators.required, notBlank, Validators.maxLength(KB_LIMITS.nameMax), noControlCharacters]],
    description: ['', [Validators.maxLength(KB_LIMITS.descriptionMax)]],
  });

  protected readonly phase = signal<Phase>('ready');
  protected readonly loadProblem = signal<ApiProblem | null>(null);
  protected readonly loadView = computed(() => {
    const p = this.loadProblem();
    return p ? describeProblem(p) : null;
  });
  /** The version being edited; its number goes back as If-Match. */
  protected readonly current = signal<KnowledgeBase | null>(null);
  protected readonly submitted = signal(false);
  protected readonly submitting = signal(false);
  protected readonly serverErrors = signal<Partial<Record<FieldName, string>>>({});
  protected readonly banner = signal<Banner | null>(null);

  private sub?: Subscription;

  constructor() {
    effect(() => {
      const id = this.id();
      untracked(() => (id === undefined ? this.startCreate() : this.load(id)));
    });
    for (const name of FIELD_NAMES) {
      this.form.controls[name].valueChanges.pipe(takeUntilDestroyed()).subscribe(() => {
        if (this.serverErrors()[name]) {
          this.serverErrors.update((e) => ({ ...e, [name]: undefined }));
        }
      });
    }
  }

  protected reload(): void {
    const id = this.id();
    if (id !== undefined) this.load(id);
  }

  private startCreate(): void {
    this.sub?.unsubscribe();
    this.current.set(null);
    this.phase.set('ready');
  }

  private load(id: string): void {
    this.sub?.unsubscribe();
    this.phase.set('loading');
    this.loadProblem.set(null);
    this.sub = this.api.get(id).subscribe({
      next: (kb) => {
        this.current.set(kb);
        this.form.reset({ name: kb.name, description: kb.description ?? '' });
        this.banner.set(null);
        this.serverErrors.set({});
        this.submitted.set(false);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.loadProblem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  protected errorFor(name: FieldName): string | null {
    const server = this.serverErrors()[name];
    if (server) return server;
    const control = this.form.controls[name];
    if (control.invalid && (control.touched || this.submitted())) {
      if (control.errors?.['control']) return 'Must not contain control characters.';
      return validationMessage(control);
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
    const name = v.name.trim();
    const description = v.description.trim();
    this.submitting.set(true);
    const current = this.current();
    const call =
      current === null
        ? this.api.create({ name, ...(description ? { description } : {}) })
        : this.api.update(current.knowledgeBaseId, current.version, { name, description });
    call.subscribe({
      next: (kb) => {
        this.notice.show('success', current === null ? `Knowledge base "${kb.name}" was created.` : 'Your changes were saved.');
        void this.router.navigate(['/knowledge-bases', kb.knowledgeBaseId]);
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
    if (problem.code === 'KB_NAME_CONFLICT') {
      fieldErrors.name = NAME_CONFLICT_MESSAGE;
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
      this.banner.set({ ...kbProblemView(problem), traceId: problem.traceId });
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
