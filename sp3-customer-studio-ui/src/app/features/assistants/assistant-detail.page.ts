import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, ElementRef, computed, effect, inject, input, signal, untracked, viewChild } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { ProblemView, describeProblem } from '../../core/api/problem-view';
import { NoticeService } from '../../shared/notice.service';
import { StateMessage } from '../../shared/state-message';
import { AssistantApi } from './assistant.api';
import { AssistantDetail } from './assistant.models';
import { assistantProblemView } from './assistant.text';
import { AssistantAccessPanel } from './assistant-access-panel';
import { AssistantBadge } from './assistant-badge';
import { AssistantConfigPanel } from './assistant-config-panel';
import { AssistantPlaygroundPanel } from './assistant-playground-panel';
import { AssistantVersionsPanel } from './assistant-versions-panel';

type Phase = 'loading' | 'ready' | 'error';
type Tab = 'config' | 'access' | 'versions' | 'try';
type Action = 'publish' | 'archive' | 'restore';
type Banner = ProblemView & { traceId: string | null; stale: boolean; details: { field: string; message: string }[] };

export const TABS: readonly { id: Tab; label: string }[] = [
  { id: 'config', label: 'Configuration' },
  { id: 'access', label: 'Access' },
  { id: 'versions', label: 'Versions' },
  { id: 'try', label: 'Try a question' },
];

/** The assistant editor: configuration, access, versions and a retrieval preview, with publish and archive. */
@Component({
  selector: 'app-assistant-detail-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    DatePipe,
    RouterLink,
    StateMessage,
    AssistantBadge,
    AssistantConfigPanel,
    AssistantAccessPanel,
    AssistantVersionsPanel,
    AssistantPlaygroundPanel,
  ],
  templateUrl: './assistant-detail.page.html',
})
export class AssistantDetailPage {
  private readonly api = inject(AssistantApi);
  private readonly notice = inject(NoticeService);

  readonly assistantId = input.required<string>({ alias: 'id' });

  protected readonly tabs = TABS;
  protected readonly phase = signal<Phase>('loading');
  protected readonly detail = signal<AssistantDetail | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });
  protected readonly tab = signal<Tab>('config');
  /** Tabs are created when first opened and then kept, so unsaved edits survive switching tabs. */
  protected readonly opened = signal<ReadonlySet<Tab>>(new Set<Tab>(['config']));
  protected readonly configDirty = signal(false);
  protected readonly editable = computed(() => this.detail()?.summary.status !== 'ARCHIVED');
  protected readonly canPublish = computed(() => {
    const d = this.detail();
    return !!d && d.summary.status !== 'ARCHIVED' && d.draft !== null && !this.configDirty();
  });

  private readonly dialog = viewChild<ElementRef<HTMLDialogElement>>('confirmDialog');
  protected readonly pending = signal<Action | null>(null);
  protected readonly dialogBanner = signal<Banner | null>(null);
  protected readonly submitting = signal(false);

  private sub?: Subscription;

  constructor() {
    effect(() => {
      const id = this.assistantId();
      untracked(() => this.load(id));
    });
  }

  protected reload(): void {
    this.load(this.assistantId());
  }

  private load(id: string): void {
    this.sub?.unsubscribe();
    this.phase.set('loading');
    this.problem.set(null);
    this.sub = this.api.get(id).subscribe({
      next: (d) => {
        this.detail.set(d);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  /** A panel changed the assistant: take over the new state (and with it the version used for If-Match). */
  protected onDetail(d: AssistantDetail): void {
    this.detail.set(d);
  }

  /** The access list changed; read the assistant again so the summary and version stay current. */
  protected onAccessChanged(): void {
    const id = this.assistantId();
    this.api.get(id).subscribe({ next: (d) => this.detail.set(d), error: () => undefined });
  }

  protected select(tab: Tab): void {
    this.tab.set(tab);
    this.opened.update((s) => (s.has(tab) ? s : new Set([...s, tab])));
  }

  protected onTabKey(event: KeyboardEvent, index: number): void {
    const last = this.tabs.length - 1;
    let next = index;
    if (event.key === 'ArrowRight') next = index === last ? 0 : index + 1;
    else if (event.key === 'ArrowLeft') next = index === 0 ? last : index - 1;
    else if (event.key === 'Home') next = 0;
    else if (event.key === 'End') next = last;
    else return;
    event.preventDefault();
    this.select(this.tabs[next].id);
    (document.getElementById('tab-' + this.tabs[next].id) as HTMLElement | null)?.focus();
  }

  protected open(action: Action): void {
    this.pending.set(action);
    this.dialogBanner.set(null);
    this.dialog()?.nativeElement.showModal();
  }

  protected cancel(): void {
    this.dialog()?.nativeElement.close();
  }

  protected onDialogClosed(): void {
    this.pending.set(null);
  }

  protected confirm(): void {
    const d = this.detail();
    const action = this.pending();
    if (!d || !action || this.submitting()) return;
    const id = d.summary.assistantId;
    const v = d.summary.version;
    this.dialogBanner.set(null);
    this.submitting.set(true);
    const call = action === 'publish' ? this.api.publish(id, v) : action === 'archive' ? this.api.archive(id, v) : this.api.restore(id, v);
    call.subscribe({
      next: (updated) => {
        this.submitting.set(false);
        this.detail.set(updated);
        this.notice.show(
          'success',
          action === 'publish' ? 'Published. The new version is live.' : action === 'archive' ? 'Assistant archived.' : 'Assistant restored.',
        );
        this.dialog()?.nativeElement.close();
      },
      error: (e: unknown) => {
        this.submitting.set(false);
        const p = toApiProblem(e);
        this.dialogBanner.set({ ...assistantProblemView(p), traceId: p.traceId, details: p.details });
      },
    });
  }

  protected reloadAfterConflict(): void {
    this.dialog()?.nativeElement.close();
    this.reload();
  }
}
