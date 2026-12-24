import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { NoticeService } from '../../shared/notice.service';
import { AssistantApi } from './assistant.api';
import { ASSISTANT_LIMITS, assistantProblemView, fieldMessage } from './assistant.text';

/** Creates the assistant with a name and a description; everything else is set in the editor that opens next. */
@Component({
  selector: 'app-assistant-new-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterLink],
  templateUrl: './assistant-new.page.html',
})
export class AssistantNewPage {
  private readonly api = inject(AssistantApi);
  private readonly router = inject(Router);
  private readonly notice = inject(NoticeService);

  protected readonly limits = ASSISTANT_LIMITS;
  protected readonly name = signal('');
  protected readonly description = signal('');
  protected readonly submitting = signal(false);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly localName = signal<string | null>(null);

  protected readonly nameError = computed(() => this.localName() ?? fieldMessage(this.problem(), 'name'));
  protected readonly descriptionError = computed(() => fieldMessage(this.problem(), 'description'));
  protected readonly banner = computed(() => {
    const p = this.problem();
    if (!p) return null;
    if (p.details.length > 0 && p.code === 'VALIDATION_FAILED') return null;
    return assistantProblemView(p);
  });

  protected submit(): void {
    if (this.submitting()) return;
    const name = this.name().trim();
    this.problem.set(null);
    if (!name) {
      this.localName.set('Enter a name.');
      return;
    }
    if (name.length > ASSISTANT_LIMITS.nameMax) {
      this.localName.set(`Use at most ${ASSISTANT_LIMITS.nameMax} characters.`);
      return;
    }
    this.localName.set(null);
    this.submitting.set(true);
    const description = this.description().trim();
    this.api.create(description ? { name, description } : { name }).subscribe({
      next: (created) => {
        this.submitting.set(false);
        this.notice.show('success', 'Assistant created. Set it up and publish it when it is ready.');
        void this.router.navigate(['/assistants', created.summary.assistantId]);
      },
      error: (e: unknown) => {
        this.submitting.set(false);
        this.problem.set(toApiProblem(e));
      },
    });
  }
}
