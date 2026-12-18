import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, throwError } from 'rxjs';
import { toApiProblem } from '../../core/api/api-problem';
import { API_BASE_URL } from '../../core/config/api-config';
import { Page } from '../tenants/tenant.models';
import {
  CatalogModel,
  ConnectionTestResult,
  CreateModelBody,
  CreateProviderBody,
  ModelListParams,
  ModelProvider,
  ModelPurpose,
  ModelStatus,
  PriceBody,
  ProviderStatus,
  TenantModelAccess,
  UpdateProviderBody,
} from './model.models';

/** HTTP client for the platform's model management endpoints. Every error is converted to an ApiProblem. */
@Injectable({ providedIn: 'root' })
export class ModelAdminApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);

  // ---- providers ----
  providers(): Observable<ModelProvider[]> {
    return this.http.get<ModelProvider[]>(`${this.base}/platform/model-providers`).pipe(this.mapError());
  }

  createProvider(body: CreateProviderBody): Observable<ModelProvider> {
    return this.http.post<ModelProvider>(`${this.base}/platform/model-providers`, body).pipe(this.mapError());
  }

  updateProvider(id: string, version: number, body: UpdateProviderBody): Observable<ModelProvider> {
    return this.http
      .patch<ModelProvider>(this.providerUrl(id), body, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  approveProvider(id: string, version: number, note: string | null): Observable<ModelProvider> {
    return this.http
      .post<ModelProvider>(`${this.providerUrl(id)}/approval`, { note }, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  setProviderStatus(id: string, version: number, status: ProviderStatus): Observable<ModelProvider> {
    return this.http
      .patch<ModelProvider>(`${this.providerUrl(id)}/status`, { status }, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  /** Sends the NAME of a secret. The API refuses anything that looks like a key value. */
  setSecretReference(id: string, version: number, secretReference: string): Observable<ModelProvider> {
    return this.http
      .put<ModelProvider>(`${this.providerUrl(id)}/secret-reference`, { secretReference }, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  // ---- catalogue ----
  models(p: ModelListParams): Observable<Page<CatalogModel>> {
    let params = new HttpParams().set('page', p.page).set('size', p.size);
    if (p.providerId) params = params.set('providerId', p.providerId);
    if (p.status) params = params.set('status', p.status);
    if (p.purpose) params = params.set('purpose', p.purpose);
    if (p.q?.trim()) params = params.set('q', p.q.trim());
    return this.http.get<Page<CatalogModel>>(`${this.base}/platform/models`, { params }).pipe(this.mapError());
  }

  createModel(body: CreateModelBody): Observable<CatalogModel> {
    return this.http.post<CatalogModel>(`${this.base}/platform/models`, body).pipe(this.mapError());
  }

  setModelStatus(id: string, version: number, status: ModelStatus): Observable<CatalogModel> {
    return this.http
      .patch<CatalogModel>(`${this.modelUrl(id)}/status`, { status }, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  setPrice(id: string, version: number, body: PriceBody): Observable<CatalogModel> {
    return this.http
      .put<CatalogModel>(`${this.modelUrl(id)}/price`, body, { headers: this.ifMatch(version) })
      .pipe(this.mapError());
  }

  /** Sends one tiny prompt through the gateway. Always answers 200; failures arrive as ok=false with an errorCode. */
  testConnection(modelId: string): Observable<ConnectionTestResult> {
    return this.http.post<ConnectionTestResult>(`${this.modelUrl(modelId)}/test-connection`, null).pipe(this.mapError());
  }

  // ---- tenant access ----
  tenantAccess(tenantId: string): Observable<TenantModelAccess[]> {
    return this.http.get<TenantModelAccess[]>(this.accessUrl(tenantId)).pipe(this.mapError());
  }

  setTenantAccess(tenantId: string, modelId: string, purpose: ModelPurpose, enabled: boolean): Observable<TenantModelAccess> {
    return this.http.put<TenantModelAccess>(this.accessUrl(tenantId), { modelId, purpose, enabled }).pipe(this.mapError());
  }

  private providerUrl(id: string): string {
    return `${this.base}/platform/model-providers/${encodeURIComponent(id)}`;
  }

  private modelUrl(id: string): string {
    return `${this.base}/platform/models/${encodeURIComponent(id)}`;
  }

  private accessUrl(tenantId: string): string {
    return `${this.base}/tenants/${encodeURIComponent(tenantId)}/model-access`;
  }

  private ifMatch(version: number): HttpHeaders {
    return new HttpHeaders({ 'If-Match': `"${version}"` });
  }

  private mapError<T>() {
    return catchError<T, Observable<never>>((e: unknown) => throwError(() => toApiProblem(e)));
  }
}
