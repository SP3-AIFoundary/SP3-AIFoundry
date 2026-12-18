package com.sp3.foundry.platform.aimodel;

import com.sp3.foundry.platform.aimodel.ModelRegistryRepository.ModelRow;
import com.sp3.foundry.platform.aimodel.ModelRegistryRepository.ProviderRow;
import com.sp3.foundry.platform.aimodel.gateway.ChatMessage;
import com.sp3.foundry.platform.aimodel.gateway.ChatRequest;
import com.sp3.foundry.platform.aimodel.gateway.ChatResult;
import com.sp3.foundry.platform.aimodel.gateway.GatewayException;
import com.sp3.foundry.platform.aimodel.gateway.GatewayTarget;
import com.sp3.foundry.platform.aimodel.gateway.ModelGateway;
import com.sp3.foundry.platform.aimodel.gateway.ProviderSettings;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.data.RlsContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * "Test connection" (decision B-11): sends one fixed, tiny prompt to a catalogue model through the gateway so an
 * administrator can check the key, the model code and the network before activating a provider. The provider may still
 * be DISABLED. No database transaction is open while the provider is being called. The reply text is not returned or
 * stored; only success, the normalised error code, latency and token usage are. Every test is audited.
 */
@Service
public class ModelConnectionTestService {

    private static final Logger log = LoggerFactory.getLogger(ModelConnectionTestService.class);
    static final String PROMPT = "Reply with the single word: ok";
    /** Generous on purpose: reasoning models spend part of the budget before they answer. */
    static final int MAX_OUTPUT_TOKENS = 512;

    private final ModelRegistryRepository repository;
    private final PlatformCallerGuard guard;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final ModelGateway gateway;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;

    public ModelConnectionTestService(ModelRegistryRepository repository, PlatformCallerGuard guard, RlsContext rls,
                                      AuditRecorder audit, ModelGateway gateway, PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.guard = guard;
        this.rls = rls;
        this.audit = audit;
        this.gateway = gateway;
        this.tx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    private record Loaded(ModelRow model, ProviderRow provider) {}

    public ModelDtos.ConnectionTestResponse test(UUID caller, UUID modelId) {
        Loaded loaded = readTx.execute(s -> {
            guard.require(caller, ModelPermissions.PLATFORM_MODEL_MANAGE);
            ModelRow model = repository.findModel(modelId)
                    .orElseThrow(() -> ApiException.notFound("MODEL_NOT_FOUND", "The model does not exist."));
            ProviderRow provider = repository.findProvider(model.providerId())
                    .orElseThrow(() -> ApiException.notFound("PROVIDER_NOT_FOUND", "The provider does not exist."));
            return new Loaded(model, provider);
        });
        ModelRow model = loaded.model();
        ProviderRow provider = loaded.provider();
        if (!model.supportsChat()) {
            throw ApiException.validation("modelId", "Only chat models can be tested at present.");
        }
        if (provider.secretReference() == null) {
            throw ApiException.conflict("PROVIDER_SECRET_MISSING", "Set a secret reference for this provider before testing it.");
        }

        ProviderSettings settings = new ProviderSettings(provider.code(), provider.connectTimeoutMs(), provider.readTimeoutMs(),
                provider.maxRetries(), provider.breakerFailureRatePercent(), provider.breakerOpenSeconds());
        ChatRequest request = new ChatRequest(List.of(new ChatMessage(ChatMessage.Role.USER, PROMPT)), MAX_OUTPUT_TOKENS, null);

        long started = System.nanoTime();
        ModelDtos.ConnectionTestResponse response;
        try {
            ChatResult result = gateway.chat(new GatewayTarget(settings, model.modelCode(), provider.secretReference()), request);
            response = new ModelDtos.ConnectionTestResponse(true, null, elapsedMs(started), result.usage().inputTokens(),
                    result.usage().outputTokens(), provider.code(), model.modelCode());
        } catch (GatewayException e) {
            response = new ModelDtos.ConnectionTestResponse(false, e.code().name(), elapsedMs(started), null, null,
                    provider.code(), model.modelCode());
        }

        ModelDtos.ConnectionTestResponse outcome = response;
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("provider", provider.code());
        if (!outcome.ok()) {
            details.put("errorCode", outcome.errorCode());
        }
        tx.executeWithoutResult(s -> {
            rls.apply(null, caller, true);
            audit.record(new AuditEvent(null, caller, "MODEL_CONNECTION_TESTED", "MODEL", modelId.toString(),
                    outcome.ok() ? AuditOutcome.SUCCESS : AuditOutcome.FAILURE, details));
        });
        log.info("MODEL_CONNECTION_TESTED actor={} model={} ok={} error={}", caller, modelId, outcome.ok(), outcome.errorCode());
        return outcome;
    }

    private static long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }
}
