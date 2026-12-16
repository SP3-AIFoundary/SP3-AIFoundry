package com.sp3.foundry.platform.aimodel;

import com.sp3.foundry.platform.aimodel.ModelDtos.ApprovalRequest;
import com.sp3.foundry.platform.aimodel.ModelDtos.CreateModelRequest;
import com.sp3.foundry.platform.aimodel.ModelDtos.CreateProviderRequest;
import com.sp3.foundry.platform.aimodel.ModelDtos.ModelResponse;
import com.sp3.foundry.platform.aimodel.ModelDtos.PriceRequest;
import com.sp3.foundry.platform.aimodel.ModelDtos.ProviderResponse;
import com.sp3.foundry.platform.aimodel.ModelDtos.SetTenantAccessRequest;
import com.sp3.foundry.platform.aimodel.ModelDtos.TenantAccessResponse;
import com.sp3.foundry.platform.aimodel.ModelDtos.TenantModelResponse;
import com.sp3.foundry.platform.aimodel.ModelDtos.UpdateModelRequest;
import com.sp3.foundry.platform.aimodel.ModelDtos.UpdateProviderRequest;
import com.sp3.foundry.platform.aimodel.ModelRegistryRepository.AccessRow;
import com.sp3.foundry.platform.aimodel.ModelRegistryRepository.ModelRow;
import com.sp3.foundry.platform.aimodel.ModelRegistryRepository.ProviderRow;
import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.tenant.Tenant;
import com.sp3.foundry.platform.tenant.TenantService;
import com.sp3.foundry.platform.tenant.TenantStatus;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The model registry (EPIC-03 slice 3a): providers, secret references, the model catalogue and tenant model access.
 *
 * <p>Rules: every platform-side method re-verifies the caller in the database and runs its writes in a platform-scoped
 * transaction (the database refuses writes otherwise); every change to a provider or model carries the row's version
 * (If-Match); a provider can only be ACTIVE after an approval is recorded and a secret reference is set; the secret
 * reference is a name, never a value, and is never logged or placed in an audit entry; tenants get no access unless a
 * platform administrator enabled a model for them.
 */
@Service
public class ModelRegistryService {

    private static final Logger log = LoggerFactory.getLogger(ModelRegistryService.class);

    private static final Pattern PROVIDER_CODE = Pattern.compile("^[A-Z][A-Z0-9_]{1,29}$");
    private static final Pattern MODEL_CODE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:/-]{0,199}$");
    private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");
    private static final Set<String> STATUSES = Set.of("ACTIVE", "DISABLED");
    private static final Set<String> PURPOSES = Set.of("CHAT", "EMBEDDING");
    private static final BigDecimal MAX_PRICE = new BigDecimal("99999999.999999");

    // Proposed defaults (decision B-09, to be confirmed).
    static final int DEFAULT_CONNECT_TIMEOUT_MS = 5000;
    static final int DEFAULT_READ_TIMEOUT_MS = 60000;
    static final int DEFAULT_MAX_RETRIES = 2;
    static final int DEFAULT_BREAKER_RATE = 50;
    static final int DEFAULT_BREAKER_OPEN_SECONDS = 30;

    private final ModelRegistryRepository repository;
    private final PlatformCallerGuard guard;
    private final SecretReferencePolicy secretPolicy;
    private final TenantService tenants;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;

    public ModelRegistryService(ModelRegistryRepository repository, PlatformCallerGuard guard, SecretReferencePolicy secretPolicy,
                                TenantService tenants, RlsContext rls, AuditRecorder audit, Clock clock,
                                PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.guard = guard;
        this.secretPolicy = secretPolicy;
        this.tenants = tenants;
        this.rls = rls;
        this.audit = audit;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    // ---- providers -----------------------------------------------------------------------------------------------

    public List<ProviderResponse> listProviders(UUID caller) {
        return readTx.execute(s -> {
            guard.require(caller, ModelPermissions.PLATFORM_MODEL_READ, ModelPermissions.PLATFORM_MODEL_MANAGE);
            return repository.listProviders().stream().map(ModelRegistryService::toResponse).toList();
        });
    }

    public ProviderResponse getProvider(UUID caller, UUID id) {
        return readTx.execute(s -> {
            guard.require(caller, ModelPermissions.PLATFORM_MODEL_READ, ModelPermissions.PLATFORM_MODEL_MANAGE);
            return toResponse(repository.findProvider(id).orElseThrow(ModelRegistryService::providerNotFound));
        });
    }

    public ProviderResponse createProvider(UUID caller, CreateProviderRequest request) {
        List<FieldIssue> issues = new ArrayList<>();
        String code = request.code() == null ? "" : request.code().trim();
        if (!PROVIDER_CODE.matcher(code).matches()) {
            issues.add(new FieldIssue("code", "Must be 2 to 30 characters: capital letters, digits and underscores, starting with a letter."));
        }
        String name = cleanName(request.name(), issues);
        int connect = orDefault(request.connectTimeoutMs(), DEFAULT_CONNECT_TIMEOUT_MS);
        int read = orDefault(request.readTimeoutMs(), DEFAULT_READ_TIMEOUT_MS);
        int retries = orDefault(request.maxRetries(), DEFAULT_MAX_RETRIES);
        int rate = orDefault(request.breakerFailureRatePercent(), DEFAULT_BREAKER_RATE);
        int open = orDefault(request.breakerOpenSeconds(), DEFAULT_BREAKER_OPEN_SECONDS);
        checkResilience(connect, read, retries, rate, open, issues);
        failIf(issues);
        try {
            return tx.execute(s -> {
                platformWrite(caller, ModelPermissions.PLATFORM_MODEL_MANAGE);
                UUID id = repository.insertProvider(code, name, connect, read, retries, rate, open, caller);
                audit(null, caller, "MODEL_PROVIDER_CREATED", "MODEL_PROVIDER", id, Map.of("code", code));
                return toResponse(repository.findProvider(id).orElseThrow());
            });
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("PROVIDER_CODE_CONFLICT", "A provider with this code already exists.");
        }
    }

    public ProviderResponse updateProvider(UUID caller, UUID id, long version, UpdateProviderRequest request) {
        return tx.execute(s -> {
            platformWrite(caller, ModelPermissions.PLATFORM_MODEL_MANAGE);
            ProviderRow current = lockProvider(id, version);
            List<FieldIssue> issues = new ArrayList<>();
            String name = request.name() == null ? current.name() : cleanName(request.name(), issues);
            int connect = orDefault(request.connectTimeoutMs(), current.connectTimeoutMs());
            int read = orDefault(request.readTimeoutMs(), current.readTimeoutMs());
            int retries = orDefault(request.maxRetries(), current.maxRetries());
            int rate = orDefault(request.breakerFailureRatePercent(), current.breakerFailureRatePercent());
            int open = orDefault(request.breakerOpenSeconds(), current.breakerOpenSeconds());
            checkResilience(connect, read, retries, rate, open, issues);
            failIf(issues);
            List<String> changed = new ArrayList<>();
            addIf(changed, "name", !name.equals(current.name()));
            addIf(changed, "connectTimeoutMs", connect != current.connectTimeoutMs());
            addIf(changed, "readTimeoutMs", read != current.readTimeoutMs());
            addIf(changed, "maxRetries", retries != current.maxRetries());
            addIf(changed, "breakerFailureRatePercent", rate != current.breakerFailureRatePercent());
            addIf(changed, "breakerOpenSeconds", open != current.breakerOpenSeconds());
            if (!changed.isEmpty()) {
                repository.updateProviderSettings(id, name, connect, read, retries, rate, open, caller);
                audit(null, caller, "MODEL_PROVIDER_UPDATED", "MODEL_PROVIDER", id, Map.of("changed", changed));
            }
            return toResponse(repository.findProvider(id).orElseThrow());
        });
    }

    /** Records that an administrator reviewed the provider's terms, data residency and retention (decision B-10). */
    public ProviderResponse approveProvider(UUID caller, UUID id, long version, ApprovalRequest request) {
        String note = request == null || request.note() == null ? null : request.note().trim();
        if (note != null && note.length() > 2000) {
            throw ApiException.validation("note", "Must be at most 2000 characters.");
        }
        String stored = note == null || note.isEmpty() ? null : note;
        return tx.execute(s -> {
            platformWrite(caller, ModelPermissions.PLATFORM_MODEL_MANAGE);
            lockProvider(id, version);
            repository.recordApproval(id, stored, caller);
            audit(null, caller, "MODEL_PROVIDER_APPROVED", "MODEL_PROVIDER", id, Map.of("hasNote", stored != null));
            return toResponse(repository.findProvider(id).orElseThrow());
        });
    }

    public ProviderResponse setProviderStatus(UUID caller, UUID id, long version, String status) {
        String target = requireStatus(status);
        return tx.execute(s -> {
            platformWrite(caller, ModelPermissions.PLATFORM_MODEL_MANAGE);
            ProviderRow current = lockProvider(id, version);
            if (!target.equals(current.status())) {
                if ("ACTIVE".equals(target)) {
                    if (current.approvedBy() == null) {
                        throw ApiException.conflict("PROVIDER_NOT_APPROVED",
                                "Record the approval of this provider before activating it.");
                    }
                    if (current.secretReference() == null) {
                        throw ApiException.conflict("PROVIDER_SECRET_MISSING",
                                "Set the secret reference of this provider before activating it.");
                    }
                }
                repository.setProviderStatus(id, target, caller);
                audit(null, caller, "ACTIVE".equals(target) ? "MODEL_PROVIDER_ACTIVATED" : "MODEL_PROVIDER_DISABLED",
                        "MODEL_PROVIDER", id, Map.of("previousStatus", current.status()));
            }
            return toResponse(repository.findProvider(id).orElseThrow());
        });
    }

    /** Sets or replaces the name of the secret that holds the provider credential. Only a name is accepted. */
    public ProviderResponse setSecretReference(UUID caller, UUID id, long version, String reference) {
        SecretReferencePolicy.Scheme scheme = secretPolicy.validate(reference);
        String value = secretPolicy.normalise(reference);
        return tx.execute(s -> {
            platformWrite(caller, ModelPermissions.PLATFORM_MODEL_MANAGE);
            lockProvider(id, version);
            repository.upsertSecretReference(id, value, caller);
            // The audit entry names the scheme only, never the reference.
            audit(null, caller, "MODEL_PROVIDER_SECRET_REF_SET", "MODEL_PROVIDER", id, Map.of("scheme", scheme.name()));
            return toResponse(repository.findProvider(id).orElseThrow());
        });
    }

    // ---- catalogue -----------------------------------------------------------------------------------------------

    public PageResponse<ModelResponse> listModels(UUID caller, UUID provider, String status, String purpose, String q,
                                                  int page, int size) {
        checkPaging(page, size);
        String statusFilter = optionalEnum(status, STATUSES, "status");
        String purposeFilter = optionalEnum(purpose, PURPOSES, "purpose");
        String pattern = searchPattern(q);
        return readTx.execute(s -> {
            guard.require(caller, ModelPermissions.PLATFORM_MODEL_READ, ModelPermissions.PLATFORM_MODEL_MANAGE);
            List<ModelResponse> items = repository.listModels(provider, statusFilter, purposeFilter, pattern, size, page * size)
                    .stream().map(ModelRegistryService::toResponse).toList();
            long total = repository.countModels(provider, statusFilter, purposeFilter, pattern);
            return new PageResponse<>(items, page, size, total, (int) Math.ceil(total / (double) size));
        });
    }

    public ModelResponse getModel(UUID caller, UUID id) {
        return readTx.execute(s -> {
            guard.require(caller, ModelPermissions.PLATFORM_MODEL_READ, ModelPermissions.PLATFORM_MODEL_MANAGE);
            return toResponse(repository.findModel(id).orElseThrow(ModelRegistryService::modelNotFound));
        });
    }

    public ModelResponse createModel(UUID caller, CreateModelRequest request) {
        List<FieldIssue> issues = new ArrayList<>();
        if (request.providerId() == null) {
            issues.add(new FieldIssue("providerId", "Is required."));
        }
        String code = request.modelCode() == null ? "" : request.modelCode().trim();
        if (!MODEL_CODE.matcher(code).matches()) {
            issues.add(new FieldIssue("modelCode", "Must be the provider's model identifier: letters, digits and . _ : / -, up to 200 characters."));
        }
        String name = cleanName(request.displayName(), issues, 200, "displayName");
        boolean chat = Boolean.TRUE.equals(request.supportsChat());
        boolean embedding = Boolean.TRUE.equals(request.supportsEmbedding());
        boolean streaming = Boolean.TRUE.equals(request.supportsStreaming());
        boolean structured = Boolean.TRUE.equals(request.supportsStructuredOutput());
        checkCapabilities(chat, embedding, streaming, structured, request.embeddingDimensions(),
                request.contextWindowTokens(), request.maxOutputTokens(), issues);
        String notes = cleanNotes(request.notes(), issues);
        failIf(issues);
        try {
            return tx.execute(s -> {
                platformWrite(caller, ModelPermissions.PLATFORM_MODEL_MANAGE);
                repository.findProvider(request.providerId()).orElseThrow(ModelRegistryService::providerNotFound);
                UUID id = repository.insertModel(request.providerId(), code, name, chat, embedding, streaming, structured,
                        request.contextWindowTokens(), request.maxOutputTokens(), embedding ? request.embeddingDimensions() : null,
                        notes, caller);
                audit(null, caller, "MODEL_CREATED", "MODEL", id, Map.of("modelCode", code));
                return toResponse(repository.findModel(id).orElseThrow());
            });
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("MODEL_CODE_CONFLICT", "This provider already has a model with this code.");
        }
    }

    public ModelResponse updateModel(UUID caller, UUID id, long version, UpdateModelRequest request) {
        return tx.execute(s -> {
            platformWrite(caller, ModelPermissions.PLATFORM_MODEL_MANAGE);
            ModelRow current = lockModel(id, version);
            List<FieldIssue> issues = new ArrayList<>();
            String name = request.displayName() == null ? current.displayName() : cleanName(request.displayName(), issues, 200, "displayName");
            boolean streaming = request.supportsStreaming() == null ? current.supportsStreaming() : request.supportsStreaming();
            boolean structured = request.supportsStructuredOutput() == null ? current.supportsStructuredOutput() : request.supportsStructuredOutput();
            Integer context = request.contextWindowTokens() == null ? current.contextWindowTokens() : request.contextWindowTokens();
            Integer maxOutput = request.maxOutputTokens() == null ? current.maxOutputTokens() : request.maxOutputTokens();
            String notes = request.notes() == null ? current.notes() : cleanNotes(request.notes(), issues);
            checkCapabilities(current.supportsChat(), current.supportsEmbedding(), streaming, structured,
                    current.embeddingDimensions(), context, maxOutput, issues);
            failIf(issues);
            List<String> changed = new ArrayList<>();
            addIf(changed, "displayName", !name.equals(current.displayName()));
            addIf(changed, "supportsStreaming", streaming != current.supportsStreaming());
            addIf(changed, "supportsStructuredOutput", structured != current.supportsStructuredOutput());
            addIf(changed, "contextWindowTokens", !java.util.Objects.equals(context, current.contextWindowTokens()));
            addIf(changed, "maxOutputTokens", !java.util.Objects.equals(maxOutput, current.maxOutputTokens()));
            addIf(changed, "notes", !java.util.Objects.equals(notes, current.notes()));
            if (!changed.isEmpty()) {
                repository.updateModel(id, name, streaming, structured, context, maxOutput, notes, caller);
                audit(null, caller, "MODEL_UPDATED", "MODEL", id, Map.of("changed", changed));
            }
            return toResponse(repository.findModel(id).orElseThrow());
        });
    }

    /** Replaces the administrator-entered price estimate; every field null clears it. */
    public ModelResponse setModelPrice(UUID caller, UUID id, long version, PriceRequest request) {
        List<FieldIssue> issues = new ArrayList<>();
        boolean cleared = request.inputPricePerMillion() == null && request.outputPricePerMillion() == null
                && request.currency() == null && request.asOf() == null;
        String currency = request.currency() == null ? null : request.currency().trim().toUpperCase(Locale.ROOT);
        if (!cleared) {
            checkPrice(request.inputPricePerMillion(), "inputPricePerMillion", issues);
            checkPrice(request.outputPricePerMillion(), "outputPricePerMillion", issues);
            if (request.inputPricePerMillion() == null && request.outputPricePerMillion() == null) {
                issues.add(new FieldIssue("inputPricePerMillion", "Enter at least one price, or leave everything empty to clear."));
            }
            if (currency == null || !CURRENCY.matcher(currency).matches()) {
                issues.add(new FieldIssue("currency", "Must be a three-letter currency code such as USD."));
            }
            if (request.asOf() == null) {
                issues.add(new FieldIssue("asOf", "Is required: the date you checked the provider's price list."));
            } else if (request.asOf().isAfter(LocalDate.now(clock.withZone(ZoneOffset.UTC)))) {
                issues.add(new FieldIssue("asOf", "Cannot be in the future."));
            }
        }
        failIf(issues);
        return tx.execute(s -> {
            platformWrite(caller, ModelPermissions.PLATFORM_MODEL_MANAGE);
            lockModel(id, version);
            repository.setModelPrice(id, request.inputPricePerMillion(), request.outputPricePerMillion(), currency, request.asOf(), caller);
            audit(null, caller, "MODEL_PRICE_CHANGED", "MODEL", id, cleared ? Map.of("cleared", true) : Map.of("cleared", false, "currency", currency));
            return toResponse(repository.findModel(id).orElseThrow());
        });
    }

    public ModelResponse setModelStatus(UUID caller, UUID id, long version, String status) {
        String target = requireStatus(status);
        return tx.execute(s -> {
            platformWrite(caller, ModelPermissions.PLATFORM_MODEL_MANAGE);
            ModelRow current = lockModel(id, version);
            if (!target.equals(current.status())) {
                repository.setModelStatus(id, target, caller);
                audit(null, caller, "MODEL_STATUS_CHANGED", "MODEL", id, Map.of("from", current.status(), "to", target));
            }
            return toResponse(repository.findModel(id).orElseThrow());
        });
    }

    // ---- tenant access -------------------------------------------------------------------------------------------

    public List<TenantAccessResponse> listTenantAccess(UUID caller, UUID tenantId) {
        return readTx.execute(s -> {
            guard.require(caller, ModelPermissions.PLATFORM_TENANT_MODEL_MANAGE);
            rls.apply(tenantId, caller, true);
            tenants.get(tenantId); // 404 TENANT_NOT_FOUND
            return repository.listAccess(tenantId).stream().map(ModelRegistryService::toResponse).toList();
        });
    }

    /** Enables or disables a model for a tenant and purpose. Enabling needs an ACTIVE model of an ACTIVE provider. */
    public TenantAccessResponse setTenantAccess(UUID caller, UUID tenantId, SetTenantAccessRequest request) {
        List<FieldIssue> issues = new ArrayList<>();
        if (request.modelId() == null) {
            issues.add(new FieldIssue("modelId", "Is required."));
        }
        String purpose = request.purpose() == null ? "" : request.purpose().trim();
        if (!PURPOSES.contains(purpose)) {
            issues.add(new FieldIssue("purpose", "Must be CHAT or EMBEDDING."));
        }
        boolean enabled = request.enabled() == null || request.enabled();
        failIf(issues);
        return tx.execute(s -> {
            platformWrite(caller, ModelPermissions.PLATFORM_TENANT_MODEL_MANAGE);
            rls.apply(tenantId, caller, true);
            Tenant tenant = tenants.get(tenantId);
            if (tenant.getStatus() == TenantStatus.CLOSED) {
                throw ApiException.conflict("TENANT_CLOSED", "A closed tenant can no longer be modified.");
            }
            ModelRow model = repository.findModel(request.modelId()).orElseThrow(ModelRegistryService::modelNotFound);
            boolean supported = "CHAT".equals(purpose) ? model.supportsChat() : model.supportsEmbedding();
            if (!supported) {
                throw ApiException.validation("purpose", "This model does not support the purpose " + purpose + ".");
            }
            if (enabled) {
                if (!"ACTIVE".equals(model.status())) {
                    throw ApiException.conflict("MODEL_NOT_ACTIVE", "Activate the model before enabling it for a tenant.");
                }
                if (!"ACTIVE".equals(model.providerStatus())) {
                    throw ApiException.conflict("PROVIDER_NOT_ACTIVE", "Activate the provider before enabling its models for a tenant.");
                }
            }
            UUID configId = repository.upsertAccess(tenantId, model.id(), purpose, enabled, caller);
            audit(tenantId, caller, "TENANT_MODEL_ACCESS_CHANGED", "MODEL", model.id(),
                    Map.of("purpose", purpose, "enabled", enabled));
            return toResponse(repository.findAccess(configId).orElseThrow());
        });
    }

    /** The models the caller's own tenant may use now. The tenant comes from the verified token only. */
    public List<TenantModelResponse> listForOwnTenant(UUID caller, UUID tenantId, String purpose) {
        String purposeFilter = optionalEnum(purpose, PURPOSES, "purpose");
        return readTx.execute(s -> {
            rls.apply(tenantId, caller, false);
            return repository.listEnabledForTenant(tenantId, purposeFilter).stream()
                    .map(r -> new TenantModelResponse(r.modelId(), r.providerCode(), r.displayName(), r.purpose(),
                            r.supportsStreaming(), r.supportsStructuredOutput(), r.contextWindowTokens(),
                            r.maxOutputTokens(), r.embeddingDimensions()))
                    .toList();
        });
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    /** Re-verifies the caller and switches the transaction to platform scope so the database accepts the writes. */
    private void platformWrite(UUID caller, String permission) {
        guard.require(caller, permission);
        rls.apply(null, caller, true);
    }

    private ProviderRow lockProvider(UUID id, long version) {
        ProviderRow row = repository.findProviderForUpdate(id).orElseThrow(ModelRegistryService::providerNotFound);
        if (row.version() != version) {
            throw ApiException.conflict("PROVIDER_VERSION_CONFLICT",
                    "The provider was changed by someone else. Reload it and try again.");
        }
        return row;
    }

    private ModelRow lockModel(UUID id, long version) {
        ModelRow row = repository.findModelForUpdate(id).orElseThrow(ModelRegistryService::modelNotFound);
        if (row.version() != version) {
            throw ApiException.conflict("MODEL_VERSION_CONFLICT",
                    "The model was changed by someone else. Reload it and try again.");
        }
        return row;
    }

    private void audit(UUID tenantId, UUID actor, String action, String resourceType, UUID resourceId, Map<String, Object> details) {
        audit.record(new AuditEvent(tenantId, actor, action, resourceType, resourceId.toString(), AuditOutcome.SUCCESS, details));
        log.info("{} actor={} resource={}", action, actor, resourceId);
    }

    private static int orDefault(Integer value, int fallback) {
        return value == null ? fallback : value;
    }

    private static void addIf(List<String> list, String name, boolean condition) {
        if (condition) {
            list.add(name);
        }
    }

    private static void failIf(List<FieldIssue> issues) {
        if (!issues.isEmpty()) {
            throw ApiException.badRequest("VALIDATION_FAILED", "The request is invalid.", issues);
        }
    }

    private static String cleanName(String name, List<FieldIssue> issues) {
        return cleanName(name, issues, 100, "name");
    }

    private static String cleanName(String name, List<FieldIssue> issues, int max, String field) {
        String value = name == null ? "" : name.trim();
        if (value.isEmpty() || value.length() > max) {
            issues.add(new FieldIssue(field, "Must be between 1 and " + max + " characters."));
        }
        return value;
    }

    private static String cleanNotes(String notes, List<FieldIssue> issues) {
        if (notes == null) {
            return null;
        }
        String value = notes.trim();
        if (value.length() > 2000) {
            issues.add(new FieldIssue("notes", "Must be at most 2000 characters."));
        }
        return value.isEmpty() ? null : value;
    }

    private static void checkResilience(int connect, int read, int retries, int rate, int open, List<FieldIssue> issues) {
        range(connect, 100, 60000, "connectTimeoutMs", issues);
        range(read, 1000, 300000, "readTimeoutMs", issues);
        range(retries, 0, 5, "maxRetries", issues);
        range(rate, 1, 100, "breakerFailureRatePercent", issues);
        range(open, 1, 600, "breakerOpenSeconds", issues);
    }

    private static void range(int value, int min, int max, String field, List<FieldIssue> issues) {
        if (value < min || value > max) {
            issues.add(new FieldIssue(field, "Must be between " + min + " and " + max + "."));
        }
    }

    private static void checkCapabilities(boolean chat, boolean embedding, boolean streaming, boolean structured,
                                          Integer dimensions, Integer context, Integer maxOutput, List<FieldIssue> issues) {
        if (!chat && !embedding) {
            issues.add(new FieldIssue("supportsChat", "A model must support chat, embeddings, or both."));
        }
        if (streaming && !chat) {
            issues.add(new FieldIssue("supportsStreaming", "Streaming needs chat support."));
        }
        if (structured && !chat) {
            issues.add(new FieldIssue("supportsStructuredOutput", "Structured output needs chat support."));
        }
        if (embedding && (dimensions == null || dimensions < 1 || dimensions > 16000)) {
            issues.add(new FieldIssue("embeddingDimensions", "Required for embedding models: between 1 and 16000."));
        }
        if (!embedding && dimensions != null) {
            issues.add(new FieldIssue("embeddingDimensions", "Only for embedding models."));
        }
        if (context != null && context < 1) {
            issues.add(new FieldIssue("contextWindowTokens", "Must be positive."));
        }
        if (maxOutput != null && maxOutput < 1) {
            issues.add(new FieldIssue("maxOutputTokens", "Must be positive."));
        }
    }

    private static void checkPrice(BigDecimal price, String field, List<FieldIssue> issues) {
        if (price == null) {
            return;
        }
        if (price.signum() < 0 || price.compareTo(MAX_PRICE) > 0 || price.scale() > 6) {
            issues.add(new FieldIssue(field, "Must be between 0 and 99999999.999999 with at most 6 decimals."));
        }
    }

    private static String requireStatus(String status) {
        String value = status == null ? "" : status.trim();
        if (!STATUSES.contains(value)) {
            throw ApiException.validation("status", "Must be ACTIVE or DISABLED.");
        }
        return value;
    }

    private static String optionalEnum(String value, Set<String> allowed, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (!allowed.contains(trimmed)) {
            throw ApiException.validation(field, "Must be one of " + String.join(", ", new java.util.TreeSet<>(allowed)) + ".");
        }
        return trimmed;
    }

    private static void checkPaging(int page, int size) {
        if (page < 0 || page > 100_000) {
            throw ApiException.validation("page", "Must be between 0 and 100000.");
        }
        if (size < 1 || size > 100) {
            throw ApiException.validation("size", "Must be between 1 and 100.");
        }
    }

    private static String searchPattern(String q) {
        if (q == null || q.isBlank()) {
            return null;
        }
        String text = q.trim();
        if (text.length() > 100) {
            throw ApiException.validation("q", "Must be at most 100 characters.");
        }
        return "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private static ApiException providerNotFound() {
        return ApiException.notFound("PROVIDER_NOT_FOUND", "The provider was not found.");
    }

    private static ApiException modelNotFound() {
        return ApiException.notFound("MODEL_NOT_FOUND", "The model was not found.");
    }

    private static ProviderResponse toResponse(ProviderRow r) {
        return new ProviderResponse(r.id(), r.code(), r.name(), r.status(), r.connectTimeoutMs(), r.readTimeoutMs(),
                r.maxRetries(), r.breakerFailureRatePercent(), r.breakerOpenSeconds(), r.approvedBy() != null,
                r.approvedBy(), r.approvedAt(), r.approvalNote(), r.secretReference() != null, r.secretReference(),
                r.createdAt(), r.updatedAt(), r.version());
    }

    private static ModelResponse toResponse(ModelRow r) {
        return new ModelResponse(r.id(), r.providerId(), r.providerCode(), r.modelCode(), r.displayName(), r.status(),
                r.supportsChat(), r.supportsEmbedding(), r.supportsStreaming(), r.supportsStructuredOutput(),
                r.contextWindowTokens(), r.maxOutputTokens(), r.embeddingDimensions(), r.inputPrice(), r.outputPrice(),
                r.priceCurrency(), r.priceAsOf(), r.notes(), r.createdAt(), r.updatedAt(), r.version());
    }

    private static TenantAccessResponse toResponse(AccessRow r) {
        return new TenantAccessResponse(r.configId(), r.modelId(), r.providerCode(), r.modelCode(), r.displayName(),
                r.purpose(), r.enabled(), r.updatedAt(), r.version());
    }
}
