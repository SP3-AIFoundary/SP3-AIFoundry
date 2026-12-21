package com.sp3.foundry.platform.aimodel.gateway;

import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Resolves the secret, then calls the provider adapter with bounded retries and a per-provider circuit breaker.
 * Logs only provider code, model code, attempt and error code, never the secret reference, request or response.
 */
@Component
public class DefaultModelGateway implements ModelGateway {

    private static final Logger log = LoggerFactory.getLogger(DefaultModelGateway.class);
    private static final long BASE_BACKOFF_MS = 200;
    private static final long MAX_BACKOFF_MS = 2000;

    /** Sleeps between attempts; replaced in unit tests. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final Map<String, ProviderAdapter> adapters = new HashMap<>();
    private final List<SecretResolver> resolvers;
    private final Clock clock;
    private final Sleeper sleeper;
    private final Map<String, CircuitBreaker> breakers = new ConcurrentHashMap<>();

    @Autowired
    public DefaultModelGateway(List<ProviderAdapter> adapters, List<SecretResolver> resolvers) {
        this(adapters, resolvers, Clock.systemUTC(), Thread::sleep);
    }

    DefaultModelGateway(List<ProviderAdapter> adapters, List<SecretResolver> resolvers, Clock clock, Sleeper sleeper) {
        for (ProviderAdapter adapter : adapters) {
            this.adapters.put(adapter.providerCode(), adapter);
        }
        this.resolvers = List.copyOf(resolvers);
        this.clock = clock;
        this.sleeper = sleeper;
    }

    @Override
    public ChatResult chat(GatewayTarget target, ChatRequest request) {
        long started = clock.millis();
        ChatResult raw = invoke(target, (adapter, credential, settings) ->
                adapter.chat(target.modelCode(), request, credential, settings.connectTimeoutMs(), settings.readTimeoutMs()));
        return new ChatResult(raw.content(), raw.usage(), target.settings().providerCode(), target.modelCode(), clock.millis() - started);
    }

    @Override
    public EmbeddingResult embed(GatewayTarget target, EmbeddingRequest request) {
        long started = clock.millis();
        EmbeddingResult raw = invoke(target, (adapter, credential, settings) ->
                adapter.embed(target.modelCode(), request, credential, settings.connectTimeoutMs(), settings.readTimeoutMs()));
        return new EmbeddingResult(raw.vectors(), raw.inputTokens(), target.settings().providerCode(), target.modelCode(),
                clock.millis() - started);
    }

    @FunctionalInterface
    private interface Call<T> {
        T run(ProviderAdapter adapter, Credential credential, ProviderSettings settings);
    }

    /** Secret, breaker and bounded retries shared by every kind of provider call. */
    private <T> T invoke(GatewayTarget target, Call<T> call) {
        ProviderSettings settings = target.settings();
        String provider = settings.providerCode();
        ProviderAdapter adapter = adapters.get(provider);
        if (adapter == null) {
            throw new GatewayException(GatewayErrorCode.NO_ADAPTER);
        }
        Credential credential = resolveSecret(target.secretReference());
        CircuitBreaker breaker = breakers.computeIfAbsent(provider, key -> new CircuitBreaker(clock));

        int attempts = 1 + settings.maxRetries();
        GatewayException last = null;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            if (!breaker.tryAcquire(settings.breakerOpenSeconds())) {
                log.warn("Gateway call refused: provider={} model={} error={}", provider, target.modelCode(),
                        GatewayErrorCode.CIRCUIT_OPEN);
                throw new GatewayException(GatewayErrorCode.CIRCUIT_OPEN);
            }
            try {
                T result = call.run(adapter, credential, settings);
                breaker.recordSuccess();
                return result;
            } catch (GatewayException e) {
                last = e;
            } catch (RuntimeException e) {
                last = new GatewayException(GatewayErrorCode.PROVIDER_ERROR);
            }
            if (last.code().countsForBreaker()) {
                breaker.recordFailure(settings.breakerFailureRatePercent());
            } else {
                breaker.recordNeutral();
            }
            log.warn("Gateway call failed: provider={} model={} attempt={}/{} error={}", provider, target.modelCode(),
                    attempt, attempts, last.code());
            if (!last.code().retryable() || attempt == attempts) {
                throw last;
            }
            pause(attempt);
        }
        throw last;
    }

    private Credential resolveSecret(String reference) {
        for (SecretResolver resolver : resolvers) {
            if (resolver.supports(reference)) {
                return resolver.resolve(reference);
            }
        }
        throw new GatewayException(GatewayErrorCode.SECRET_UNAVAILABLE);
    }

    private void pause(int attempt) {
        long backoff = Math.min(MAX_BACKOFF_MS, BASE_BACKOFF_MS << (attempt - 1));
        long jitter = ThreadLocalRandom.current().nextLong(backoff / 4 + 1);
        try {
            sleeper.sleep(backoff + jitter);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GatewayException(GatewayErrorCode.PROVIDER_ERROR, e);
        }
    }
}
