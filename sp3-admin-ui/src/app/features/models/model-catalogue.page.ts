import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Observable, Subscription } from 'rxjs';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { validationMessage } from '../../shared/form-messages';
import { StateMessage } from '../../shared/state-message';
import { Page } from '../tenants/tenant.models';
import { notBlank } from '../tenants/tenant.validation';
import { ModelAdminApi } from './model.api';
import { CatalogModel, ConnectionTestResult, CreateModelBody, ModelProvider, ModelPurpose, ModelStatus } from './model.models';
import { PURPOSE_LABEL, STATUS_LABEL, capabilitiesText, codeHint, gatewayErrorText } from './model.text';

const PAGE_SIZE = 20;
type Phase = 'loading' | 'ready' | 'error';
type PanelKind = 'price' | 'status';
type Banner = { heading: string; message: string; traceId: string | null };

function optionalInt(min: number, max: number) {
  return [Validators.min(min), Validators.max(max)];
}

/**
 * Model catalogue (FR-MOD-003, FR-MOD-004): models per provider, capabilities, status and estimated prices. Prices are
 * estimates entered by an administrator, not provider invoices. The server enforces permissions and rules.
 */
@Component({
  selector: 'app-model-catalogue-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, ReactiveFormsModule, StateMessage],
  templateUrl: './model-catalogue.page.html',
})
export class ModelCataloguePage {
  private readonly api = inject(ModelAdminApi);
  private readonly session = inject(SessionService);
  private readonly fb = inject(NonNullableFormBuilder);

  protected readonly statusLabel = STATUS_LABEL;
  protected readonly purposeLabel = PURPOSE_LABEL;
  protected readonly capabilities = capabilitiesText;
  protected readonly errorText = gatewayErrorText;
  protected readonly statuses: readonly ModelStatus[] = ['ACTIVE', 'DISABLED'];
  protected readonly purposes: readonly ModelPurpose[] = ['CHAT', 'EMBEDDING'];
  protected readonly canManage = computed(() => this.session.has('PLATFORM_MODEL_MANAGE'));

  protected readonly providers = signal<ModelProvider[]>([]);
  protected readonly phase = signal<Phase>('loading');
  protected readonly data = signal<Page<CatalogModel> | null>(null);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });
  protected readonly page = signal(0);
  protected readonly filters = signal<{ providerId: string; status: ModelStatus | ''; purpose: ModelPurpose | ''; q: string }>({
    providerId: '',
    status: '',
    purpose: '',
    q: '',
  });

  protected readonly panel = signal<{ id: string; kind: PanelKind } | null>(null);
  protected readonly busyId = signal<string | null>(null);
  protected readonly banner = signal<(Banner & { modelId: string | null }) | null>(null);
  protected readonly success = signal<string | null>(null);
  protected readonly testing = signal<string | null>(null);
  protected readonly testResults = signal<Record<string, ConnectionTestResult>>({});

  protected readonly createForm = this.fb.group({
    providerId: this.fb.control('', [Validators.required]),
    modelCode: this.fb.control('', [Validators.required, notBlank, Validators.maxLength(200)]),
    displayName: this.fb.control('', [Validators.required, notBlank, Validators.maxLength(200)]),
    supportsChat: this.fb.control(true),
    supportsEmbedding: this.fb.control(false),
    supportsStreaming: this.fb.control(false),
    supportsStructuredOutput: this.fb.control(false),
    contextWindowTokens: this.fb.control<number | null>(null, optionalInt(1, 100000000)),
    maxOutputTokens: this.fb.control<number | null>(null, optionalInt(1, 100000000)),
    embeddingDimensions: this.fb.control<number | null>(null, optionalInt(1, 16000)),
    notes: this.fb.control('', [Validators.maxLength(2000)]),
  });
  protected readonly createSubmitted = signal(false);
  protected readonly creating = signal(false);

  protected readonly priceForm = this.fb.group({
    inputPricePerMillion: this.fb.control<number | null>(null, [Validators.min(0), Validators.max(99999999.999999)]),
    outputPricePerMillion: this.fb.control<number | null>(null, [Validators.min(0), Validators.max(99999999.999999)]),
    currency: this.fb.control('USD', [Validators.pattern(/^[A-Za-z]{3}$/)]),
    asOf: this.fb.control(''),
  });
  protected readonly priceSubmitted = signal(false);

  private sub?: Subscription;

  constructor() {
    this.api.providers().subscribe({ next: (l) => this.providers.set(l), error: () => this.providers.set([]) });
    this.load();
  }

  protected load(): void {
    this.sub?.unsubscribe();
    this.phase.set('loading');
    this.problem.set(null);
    const f = this.filters();
    this.sub = this.api
      .models({
        page: this.page(),
        size: PAGE_SIZE,
        providerId: f.providerId || undefined,
        status: f.status || undefined,
        purpose: f.purpose || undefined,
        q: f.q,
      })
      .subscribe({
        next: (d) => {
          this.data.set(d);
          this.phase.set('ready');
        },
        error: (e: unknown) => {
          this.problem.set(toApiProblem(e));
          this.phase.set('error');
        },
      });
  }

  protected applyFilters(providerId: string, status: string, purpose: string, q: string): void {
    this.filters.set({
      providerId,
      status: (this.statuses as readonly string[]).includes(status) ? (status as ModelStatus) : '',
      purpose: (this.purposes as readonly string[]).includes(purpose) ? (purpose as ModelPurpose) : '',
      q: q.trim(),
    });
    this.page.set(0);
    this.load();
  }

  protected clearFilters(): void {
    this.applyFilters('', '', '', '');
  }

  protected filtersActive(): boolean {
    const f = this.filters();
    return f.providerId !== '' || f.status !== '' || f.purpose !== '' || f.q !== '';
  }

  protected goTo(page: number): void {
    this.page.set(page);
    this.load();
  }

  protected createError(name: 'providerId' | 'modelCode' | 'displayName' | 'contextWindowTokens' | 'maxOutputTokens' | 'embeddingDimensions'): string | null {
    const c = this.createForm.controls[name];
    if (!(c.touched || this.createSubmitted())) return null;
    if (name === 'embeddingDimensions' && this.createForm.controls.supportsEmbedding.value && c.value === null) {
      return 'An embedding model needs its vector size (1-16000).';
    }
    if (c.errors?.['min'] || c.errors?.['max']) return 'Enter a whole number within the allowed range.';
    return c.invalid ? validationMessage(c) : null;
  }

  protected create(): void {
    this.createSubmitted.set(true);
    this.banner.set(null);
    this.success.set(null);
    const v = this.createForm.getRawValue();
    if (this.createForm.invalid) return;
    if (!v.supportsChat && !v.supportsEmbedding) {
      this.banner.set({ modelId: null, heading: 'Choose a purpose', message: 'A model must support chat, embedding or both.', traceId: null });
      return;
    }
    if (v.supportsEmbedding && v.embeddingDimensions === null) return;
    const body: CreateModelBody = {
      providerId: v.providerId,
      modelCode: v.modelCode.trim(),
      displayName: v.displayName.trim(),
      supportsChat: v.supportsChat,
      supportsEmbedding: v.supportsEmbedding,
      supportsStreaming: v.supportsStreaming,
      supportsStructuredOutput: v.supportsStructuredOutput,
      ...(v.contextWindowTokens !== null && { contextWindowTokens: v.contextWindowTokens }),
      ...(v.maxOutputTokens !== null && { maxOutputTokens: v.maxOutputTokens }),
      ...(v.supportsEmbedding && v.embeddingDimensions !== null && { embeddingDimensions: v.embeddingDimensions }),
      ...(v.notes.trim() !== '' && { notes: v.notes.trim() }),
    };
    this.creating.set(true);
    this.api.createModel(body).subscribe({
      next: (m) => {
        this.creating.set(false);
        this.createSubmitted.set(false);
        this.createForm.reset();
        this.createForm.controls.supportsChat.setValue(true);
        this.success.set(`${m.displayName} was added. It stays disabled until you activate it.`);
        this.load();
      },
      error: (e: unknown) => {
        this.creating.set(false);
        this.fail(toApiProblem(e), null);
      },
    });
  }

  protected open(m: CatalogModel, kind: PanelKind): void {
    this.banner.set(null);
    this.success.set(null);
    this.priceSubmitted.set(false);
    this.priceForm.reset({
      inputPricePerMillion: m.inputPricePerMillion,
      outputPricePerMillion: m.outputPricePerMillion,
      currency: m.priceCurrency ?? 'USD',
      asOf: m.priceAsOf ?? '',
    });
    this.panel.set({ id: m.modelId, kind });
  }

  protected close(): void {
    this.panel.set(null);
  }

  protected isOpen(m: CatalogModel, kind: PanelKind): boolean {
    const o = this.panel();
    return o?.id === m.modelId && o.kind === kind;
  }

  protected priceError(name: 'inputPricePerMillion' | 'outputPricePerMillion' | 'currency'): string | null {
    const c = this.priceForm.controls[name];
    if (!c.invalid || !(c.touched || this.priceSubmitted())) return null;
    if (name === 'currency') return 'Use a three-letter currency code such as USD.';
    return 'Enter a price of 0 or more, with at most 6 decimals.';
  }

  protected savePrice(m: CatalogModel): void {
    this.priceSubmitted.set(true);
    if (this.priceForm.invalid) return;
    const v = this.priceForm.getRawValue();
    const empty = v.inputPricePerMillion === null && v.outputPricePerMillion === null;
    if (!empty && !v.asOf) {
      this.fail(new ApiProblem(400, 'VALIDATION', 'Enter the date the price was valid ("as of").', null, []), m.modelId);
      return;
    }
    this.run(
      m,
      this.api.setPrice(m.modelId, m.version, {
        inputPricePerMillion: v.inputPricePerMillion,
        outputPricePerMillion: v.outputPricePerMillion,
        currency: empty ? null : v.currency.toUpperCase(),
        asOf: empty ? null : v.asOf,
      }),
      empty ? 'Price information cleared.' : 'Estimated price saved.',
    );
  }

  protected clearPrice(m: CatalogModel): void {
    this.run(m, this.api.setPrice(m.modelId, m.version, { inputPricePerMillion: null, outputPricePerMillion: null, currency: null, asOf: null }), 'Price information cleared.');
  }

  protected testConnection(m: CatalogModel): void {
    this.testing.set(m.modelId);
    this.banner.set(null);
    this.success.set(null);
    this.testResults.update((r) => {
      const rest = { ...r };
      delete rest[m.modelId];
      return rest;
    });
    this.api.testConnection(m.modelId).subscribe({
      next: (result) => {
        this.testing.set(null);
        this.testResults.update((r) => ({ ...r, [m.modelId]: result }));
      },
      error: (e: unknown) => {
        this.testing.set(null);
        this.fail(toApiProblem(e), m.modelId);
      },
    });
  }

  protected setStatus(m: CatalogModel, status: ModelStatus): void {
    this.run(m, this.api.setModelStatus(m.modelId, m.version, status), status === 'ACTIVE' ? `${m.displayName} is now active.` : `${m.displayName} is now disabled.`);
  }

  private run(m: CatalogModel, call: Observable<CatalogModel>, text: string): void {
    this.busyId.set(m.modelId);
    this.banner.set(null);
    this.success.set(null);
    call.subscribe({
      next: (updated) => {
        this.busyId.set(null);
        this.panel.set(null);
        this.data.update((d) => (d ? { ...d, items: d.items.map((x) => (x.modelId === updated.modelId ? updated : x)) } : d));
        this.success.set(text);
      },
      error: (e: unknown) => {
        this.busyId.set(null);
        const problem = toApiProblem(e);
        this.fail(problem, m.modelId);
        if (problem.code === 'MODEL_VERSION_CONFLICT') {
          this.panel.set(null);
          this.load();
        }
      },
    });
  }

  private fail(problem: ApiProblem, modelId: string | null): void {
    const v = describeProblem(problem);
    this.banner.set({ modelId, heading: v.heading, message: codeHint(problem.code) ?? v.message, traceId: problem.traceId });
  }
}
