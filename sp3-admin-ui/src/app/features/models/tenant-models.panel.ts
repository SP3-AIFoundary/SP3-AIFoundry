import { ChangeDetectionStrategy, Component, computed, effect, inject, input, signal, untracked } from '@angular/core';
import { ApiProblem, toApiProblem } from '../../core/api/api-problem';
import { describeProblem } from '../../core/api/problem-view';
import { SessionService } from '../../core/auth/session.service';
import { StateMessage } from '../../shared/state-message';
import { Tenant } from '../tenants/tenant.models';
import { ModelAdminApi } from './model.api';
import { CatalogModel, ModelPurpose, TenantModelAccess } from './model.models';
import { PURPOSE_LABEL, codeHint } from './model.text';

type Phase = 'loading' | 'ready' | 'error';

/**
 * "Model access" section of the tenant page (B-05): a tenant can use only the models listed and enabled here.
 * Shown only to operators who hold PLATFORM_TENANT_MODEL_MANAGE (the server requires it for reading and changing).
 */
@Component({
  selector: 'app-tenant-models-panel',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [StateMessage],
  templateUrl: './tenant-models.panel.html',
})
export class TenantModelsPanel {
  private readonly api = inject(ModelAdminApi);
  private readonly session = inject(SessionService);

  readonly tenant = input.required<Tenant>();

  protected readonly purposeLabel = PURPOSE_LABEL;
  protected readonly canRead = computed(() => this.session.has('PLATFORM_TENANT_MODEL_MANAGE'));
  protected readonly canChange = computed(() => this.canRead() && this.tenant().status !== 'CLOSED');
  protected readonly phase = signal<Phase>('loading');
  protected readonly rows = signal<TenantModelAccess[]>([]);
  protected readonly candidates = signal<CatalogModel[]>([]);
  protected readonly problem = signal<ApiProblem | null>(null);
  protected readonly view = computed(() => {
    const p = this.problem();
    return p ? describeProblem(p) : null;
  });
  protected readonly busyKey = signal<string | null>(null);
  protected readonly banner = signal<{ heading: string; message: string; traceId: string | null } | null>(null);
  protected readonly success = signal<string | null>(null);

  constructor() {
    effect(() => {
      const id = this.tenant().tenantId;
      untracked(() => {
        if (this.canRead()) this.load(id);
      });
    });
  }

  protected load(tenantId: string = this.tenant().tenantId): void {
    this.phase.set('loading');
    this.problem.set(null);
    this.api.tenantAccess(tenantId).subscribe({
      next: (r) => {
        this.rows.set(r);
        this.phase.set('ready');
        this.api.models({ page: 0, size: 100, status: 'ACTIVE' }).subscribe({
          next: (p) => this.candidates.set(p.items),
          error: () => this.candidates.set([]),
        });
      },
      error: (e: unknown) => {
        this.problem.set(toApiProblem(e));
        this.phase.set('error');
      },
    });
  }

  protected key(modelId: string, purpose: ModelPurpose): string {
    return `${modelId}:${purpose}`;
  }

  /** Active models that support a purpose and are not yet enabled for the tenant. */
  protected addable = computed(() => {
    const enabled = new Set(this.rows().filter((r) => r.enabled).map((r) => this.key(r.modelId, r.purpose)));
    const out: { model: CatalogModel; purpose: ModelPurpose }[] = [];
    for (const m of this.candidates()) {
      if (m.supportsChat && !enabled.has(this.key(m.modelId, 'CHAT'))) out.push({ model: m, purpose: 'CHAT' });
      if (m.supportsEmbedding && !enabled.has(this.key(m.modelId, 'EMBEDDING'))) out.push({ model: m, purpose: 'EMBEDDING' });
    }
    return out;
  });

  protected set(modelId: string, purpose: ModelPurpose, enabled: boolean, label: string): void {
    this.busyKey.set(this.key(modelId, purpose));
    this.banner.set(null);
    this.success.set(null);
    this.api.setTenantAccess(this.tenant().tenantId, modelId, purpose, enabled).subscribe({
      next: (updated) => {
        this.busyKey.set(null);
        this.rows.update((l) => {
          const exists = l.some((r) => r.configId === updated.configId);
          return exists ? l.map((r) => (r.configId === updated.configId ? updated : r)) : [...l, updated];
        });
        this.success.set(enabled ? `${label} is now enabled for this tenant.` : `${label} is now disabled for this tenant.`);
      },
      error: (e: unknown) => {
        this.busyKey.set(null);
        const problem = toApiProblem(e);
        const v = describeProblem(problem);
        this.banner.set({ heading: v.heading, message: codeHint(problem.code) ?? v.message, traceId: problem.traceId });
      },
    });
  }

  protected addSelected(value: string): void {
    const [modelId, purpose] = value.split(':');
    const hit = this.addable().find((a) => a.model.modelId === modelId && a.purpose === purpose);
    if (hit) this.set(hit.model.modelId, hit.purpose, true, `${hit.model.displayName} (${PURPOSE_LABEL[hit.purpose]})`);
  }
}
