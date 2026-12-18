import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Observable } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { validationMessage } from '../../shared/form-messages';
import { StateMessage } from '../../shared/state-message';
import { notBlank } from '../tenants/tenant.validation';
import { ModelAdminApi } from './model.api';
import { ModelProvider } from './model.models';
import { STATUS_LABEL, codeHint } from './model.text';

type Phase = 'loading' | 'ready' | 'error';
type PanelKind = 'approve' | 'secret' | 'settings' | 'status';
type SettingsField =
  | 'name'
  | 'connectTimeoutMs'
  | 'readTimeoutMs'
  | 'maxRetries'
  | 'breakerFailureRatePercent'
  | 'breakerOpenSeconds';
type Banner = { heading: string; message: string; traceId: string | null };

const CODE_PATTERN = /^[A-Z][A-Z0-9_]{1,29}$/;

/**
 * Model providers (FR-MOD-001): register, approve, set the secret reference, tune resilience settings, activate or
 * disable. Secret values are never entered, shown or stored here: only the NAME of a secret. The server enforces
 * every permission and rule; this page only mirrors them.
 */
@Component({
  selector: 'app-model-providers-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, ReactiveFormsModule, StateMessage],
  templateUrl: './model-providers.page.html',
})
export class ModelProvidersPage {
  private readonly api = inject(ModelAdminApi);
  private readonly session = inject(SessionService);
  private readonly fb = inject(NonNullableFormBuilder);

  protected readonly statusLabel = STATUS_LABEL;
  protected readonly canManage = computed(() => this.session.has('PLATFORM_MODEL_MANAGE'));

  protected readonly phase = signal<Phase>('loading');
  protected readonly providers = signal<ModelProvider[]>([]);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });

  protected readonly panel = signal<{ id: string; kind: PanelKind } | null>(null);
  protected readonly busyId = signal<string | null>(null);
  protected readonly banner = signal<(Banner & { providerId: string | null }) | null>(null);
  protected readonly success = signal<string | null>(null);

  protected readonly createForm = this.fb.group({
    code: this.fb.control('', [Validators.required, Validators.pattern(CODE_PATTERN)]),
    name: this.fb.control('', [Validators.required, notBlank, Validators.maxLength(100)]),
  });
  protected readonly createSubmitted = signal(false);
  protected readonly creating = signal(false);

  protected readonly approvalForm = this.fb.group({ note: this.fb.control('', [Validators.maxLength(2000)]) });
  protected readonly secretForm = this.fb.group({
    reference: this.fb.control('', [Validators.required, notBlank, Validators.maxLength(512)]),
  });
  protected readonly settingsForm = this.fb.group({
    name: this.fb.control('', [Validators.required, notBlank, Validators.maxLength(100)]),
    connectTimeoutMs: this.fb.control(5000, [Validators.required, Validators.min(100), Validators.max(60000)]),
    readTimeoutMs: this.fb.control(60000, [Validators.required, Validators.min(1000), Validators.max(300000)]),
    maxRetries: this.fb.control(2, [Validators.required, Validators.min(0), Validators.max(5)]),
    breakerFailureRatePercent: this.fb.control(50, [Validators.required, Validators.min(1), Validators.max(100)]),
    breakerOpenSeconds: this.fb.control(30, [Validators.required, Validators.min(1), Validators.max(600)]),
  });
  protected readonly panelSubmitted = signal(false);

  constructor() {
    this.load();
  }

  protected load(): void {
    this.phase.set('loading');
    this.problem.set(null);
    this.api.providers().subscribe({
      next: (list) => {
        this.providers.set(list);
        this.phase.set('ready');
      },
      error: (e: unknown) => {
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  protected createError(name: 'code' | 'name'): string | null {
    const c = this.createForm.controls[name];
    if (!c.invalid || !(c.touched || this.createSubmitted())) return null;
    return validationMessage(c, 'Use 2-30 capital letters, digits or underscores, starting with a letter (for example OPENAI).');
  }

  protected create(): void {
    this.createSubmitted.set(true);
    this.banner.set(null);
    this.success.set(null);
    if (this.createForm.invalid) return;
    const { code, name } = this.createForm.getRawValue();
    this.creating.set(true);
    this.api.createProvider({ code, name: name.trim() }).subscribe({
      next: (p) => {
        this.creating.set(false);
        this.createSubmitted.set(false);
        this.createForm.reset({ code: '', name: '' });
        this.providers.update((l) => [...l, p]);
        this.success.set(`${p.name} was registered. It stays disabled until it is approved and has a secret reference.`);
      },
      error: (e: unknown) => {
        this.creating.set(false);
        this.fail(toApiProblem(e), null);
      },
    });
  }

  protected open(p: ModelProvider, kind: PanelKind): void {
    this.banner.set(null);
    this.success.set(null);
    this.panelSubmitted.set(false);
    this.approvalForm.reset({ note: '' });
    this.secretForm.reset({ reference: '' });
    this.settingsForm.reset({
      name: p.name,
      connectTimeoutMs: p.connectTimeoutMs,
      readTimeoutMs: p.readTimeoutMs,
      maxRetries: p.maxRetries,
      breakerFailureRatePercent: p.breakerFailureRatePercent,
      breakerOpenSeconds: p.breakerOpenSeconds,
    });
    this.panel.set({ id: p.providerId, kind });
  }

  protected close(): void {
    this.panel.set(null);
  }

  protected isOpen(p: ModelProvider, kind: PanelKind): boolean {
    const o = this.panel();
    return o?.id === p.providerId && o.kind === kind;
  }

  protected secretError(): string | null {
    const c = this.secretForm.controls.reference;
    return c.invalid && (c.touched || this.panelSubmitted()) ? validationMessage(c) : null;
  }

  protected settingsError(name: SettingsField): string | null {
    const c = this.settingsForm.controls[name];
    if (!c.invalid || !(c.touched || this.panelSubmitted())) return null;
    if (c.errors?.['min'] || c.errors?.['max']) return 'Enter a whole number within the allowed range shown above.';
    return validationMessage(c);
  }

  protected approve(p: ModelProvider): void {
    this.run(p, this.api.approveProvider(p.providerId, p.version, this.approvalForm.controls.note.value.trim() || null), 'Approval recorded.');
  }

  protected saveSecret(p: ModelProvider): void {
    this.panelSubmitted.set(true);
    if (this.secretForm.invalid) return;
    const reference = this.secretForm.controls.reference.value.trim();
    // The field is cleared immediately so the text never lingers in the page, whatever the outcome.
    this.secretForm.reset({ reference: '' });
    this.run(p, this.api.setSecretReference(p.providerId, p.version, reference), 'Secret reference saved.');
  }

  protected saveSettings(p: ModelProvider): void {
    this.panelSubmitted.set(true);
    if (this.settingsForm.invalid) return;
    const v = this.settingsForm.getRawValue();
    this.run(p, this.api.updateProvider(p.providerId, p.version, { ...v, name: v.name.trim() }), 'Settings saved.');
  }

  protected setStatus(p: ModelProvider, status: 'ACTIVE' | 'DISABLED'): void {
    this.run(
      p,
      this.api.setProviderStatus(p.providerId, p.version, status),
      status === 'ACTIVE' ? `${p.name} is now active.` : `${p.name} is now disabled. Tenants can no longer use its models.`,
    );
  }

  private run(p: ModelProvider, call: Observable<ModelProvider>, text: string): void {
    this.busyId.set(p.providerId);
    this.banner.set(null);
    this.success.set(null);
    call.subscribe({
      next: (updated) => {
        this.busyId.set(null);
        this.panel.set(null);
        this.providers.update((l) => l.map((x) => (x.providerId === updated.providerId ? updated : x)));
        this.success.set(text);
      },
      error: (e: unknown) => {
        this.busyId.set(null);
        const problem = toApiProblem(e);
        this.fail(problem, p.providerId);
        if (problem.status === 409 && problem.code === 'PROVIDER_VERSION_CONFLICT') {
          this.panel.set(null);
          this.load();
        }
      },
    });
  }

  private fail(problem: ApiProblem, providerId: string | null): void {
    const v = describeProblem(problem);
    this.banner.set({
      heading: v.heading,
      message: codeHint(problem.code) ?? v.message,
      traceId: problem.traceId,
      providerId,
    });
  }
}
