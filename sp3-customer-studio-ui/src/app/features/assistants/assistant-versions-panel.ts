import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, effect, inject, input, output, signal, untracked } from '@angular/core';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { NoticeService } from '../../shared/notice.service';
import { AssistantApi } from './assistant.api';
import { AssistantDetail, AssistantVersion, VersionSummary } from './assistant.models';
import { STATE_LABEL, assistantProblemView } from './assistant.text';

type Phase = 'loading' | 'ready' | 'error';

/** Version history. An older version can be shown and copied into the draft; the live version never changes by itself. */
@Component({
  selector: 'app-assistant-versions-panel',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe],
  templateUrl: './assistant-versions-panel.html',
})
export class AssistantVersionsPanel {
  private readonly api = inject(AssistantApi);
  private readonly notice = inject(NoticeService);

  readonly detail = input.required<AssistantDetail>();
  readonly editable = input<boolean>(true);
  readonly copied = output<AssistantDetail>();

  protected readonly stateLabel = STATE_LABEL;
  protected readonly phase = signal<Phase>('loading');
  protected readonly loadProblem = signal<ApiProblem | null>(null);
  protected readonly loadView = computed(() => {
    const p = this.loadProblem();
    return p ? describeProblem(p) : null;
  });
  protected readonly versions = signal<VersionSummary[]>([]);
  protected readonly shown = signal<AssistantVersion | null>(null);
  protected readonly working = signal(false);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly banner = computed(() => {
    const p = this.problem();
    return p ? assistantProblemView(p) : null;
  });
  protected readonly confirming = signal<number | null>(null);

  private sub?: Subscription;
  private lastKey = '';

  constructor() {
    effect(() => {
      const d = this.detail();
      const key = `${d.summary.assistantId}:${d.summary.version}:${d.draft?.versionId ?? ''}:${d.published?.versionId ?? ''}`;
      untracked(() => {
        if (key === this.lastKey) return;
        this.lastKey = key;
        this.load();
      });
    });
  }

  protected load(): void {
    this.sub?.unsubscribe();
    this.phase.set('loading');
    this.loadProblem.set(null);
    this.sub = this.api.versions(this.detail().summary.assistantId).subscribe({
      next: (v) => {
        this.versions.set(v);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.loadProblem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  protected show(number: number): void {
    this.problem.set(null);
    this.api.versionDetail(this.detail().summary.assistantId, number).subscribe({
      next: (v) => this.shown.set(v),
      error: (e: unknown) => this.problem.set(toApiProblem(e)),
    });
  }

  protected closeDetail(): void {
    this.shown.set(null);
  }

  protected askCopy(number: number): void {
    this.confirming.set(number);
  }

  protected cancelCopy(): void {
    this.confirming.set(null);
  }

  protected copy(): void {
    const number = this.confirming();
    const d = this.detail();
    if (number === null || this.working()) return;
    this.working.set(true);
    this.problem.set(null);
    this.api.copyToDraft(d.summary.assistantId, d.summary.version, number).subscribe({
      next: (updated) => {
        this.working.set(false);
        this.confirming.set(null);
        this.notice.show('success', `Version ${number} was copied into the draft. It is not live until you publish it.`);
        this.copied.emit(updated);
      },
      error: (e: unknown) => {
        this.working.set(false);
        this.confirming.set(null);
        this.problem.set(toApiProblem(e));
      },
    });
  }
}
