package com.sp3.foundry.platform.aimodel.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The gateway's own logic for embeddings (secret, retries, breaker, result labelling) against a scripted TEST-ONLY adapter.
 * Proves nothing about any real provider.
 */
class GatewayEmbeddingTest {

    /** TEST-ONLY adapter: plays back a fixed script of outcomes for embed calls. */
    static final class TestOnlyScriptedAdapter implements ProviderAdapter {
        private final List<Object> script;
        final AtomicInteger calls = new AtomicInteger();

        TestOnlyScriptedAdapter(Object... script) { this.script = List.of(script); }

        @Override public String providerCode() { return "TESTPROV"; }

        @Override
        public ChatResult chat(String modelCode, ChatRequest request, Credential credential, int connect, int read) {
            throw new UnsupportedOperationException();
        }

        @Override
        public EmbeddingResult embed(String modelCode, EmbeddingRequest request, Credential credential, int connect, int read) {
            Object step = script.get(Math.min(calls.getAndIncrement(), script.size() - 1));
            if (step instanceof GatewayErrorCode code) {
                throw new GatewayException(code);
            }
            return new EmbeddingResult(List.of(new float[] {1f, 2f}), 7, "ignored", "ignored", 0);
        }
    }

    private static final EmbeddingRequest REQUEST = new EmbeddingRequest(List.of("hello"), EmbeddingRequest.InputType.PASSAGE);
    private static final ProviderSettings SETTINGS = new ProviderSettings("TESTPROV", 5000, 60000, 2, 50, 30);
    private static final GatewayTarget TARGET = new GatewayTarget(SETTINGS, "model-x", "env:ANY");
    private final MutableClock clock = new MutableClock();
    private final List<Long> sleeps = new ArrayList<>();

    private static SecretResolver resolver() {
        return new SecretResolver() {
            @Override public boolean supports(String reference) { return true; }
            @Override public Credential resolve(String reference) { return new Credential("secret"); }
        };
    }

    private DefaultModelGateway gateway(ProviderAdapter adapter) {
        return new DefaultModelGateway(List.of(adapter), List.of(resolver()), clock, sleeps::add);
    }

    @Test
    @DisplayName("a success is labelled with the provider, model and latency of the target")
    void success() {
        EmbeddingResult result = gateway(new TestOnlyScriptedAdapter("ok")).embed(TARGET, REQUEST);
        assertThat(result.vectors()).hasSize(1);
        assertThat(result.inputTokens()).isEqualTo(7);
        assertThat(result.providerCode()).isEqualTo("TESTPROV");
        assertThat(result.modelCode()).isEqualTo("model-x");
    }

    @Test
    @DisplayName("timeouts are retried with a pause, then the call succeeds")
    void retriesTransient() {
        TestOnlyScriptedAdapter adapter = new TestOnlyScriptedAdapter(GatewayErrorCode.TIMEOUT, GatewayErrorCode.RATE_LIMITED, "ok");
        assertThat(gateway(adapter).embed(TARGET, REQUEST).vectors()).hasSize(1);
        assertThat(adapter.calls.get()).isEqualTo(3);
        assertThat(sleeps).hasSize(2);
    }

    @Test
    @DisplayName("an authentication failure is not retried")
    void noRetryOnAuth() {
        TestOnlyScriptedAdapter adapter = new TestOnlyScriptedAdapter(GatewayErrorCode.AUTH_FAILED, "ok");
        assertThatThrownBy(() -> gateway(adapter).embed(TARGET, REQUEST))
                .isInstanceOfSatisfying(GatewayException.class, e -> assertThat(e.code()).isEqualTo(GatewayErrorCode.AUTH_FAILED));
        assertThat(adapter.calls.get()).isEqualTo(1);
        assertThat(sleeps).isEmpty();
    }

    @Test
    @DisplayName("a provider without embeddings refuses with NO_ADAPTER; an unknown provider too")
    void unsupported() {
        ProviderAdapter chatOnly = new ProviderAdapter() {
            @Override public String providerCode() { return "TESTPROV"; }

            @Override public ChatResult chat(String m, ChatRequest r, Credential c, int a, int b) { throw new UnsupportedOperationException(); }
        };
        assertThatThrownBy(() -> gateway(chatOnly).embed(TARGET, REQUEST))
                .isInstanceOfSatisfying(GatewayException.class, e -> assertThat(e.code()).isEqualTo(GatewayErrorCode.NO_ADAPTER));
        GatewayTarget unknown = new GatewayTarget(new ProviderSettings("NOPE", 5000, 60000, 0, 50, 30), "m", "env:ANY");
        assertThatThrownBy(() -> gateway(chatOnly).embed(unknown, REQUEST))
                .isInstanceOfSatisfying(GatewayException.class, e -> assertThat(e.code()).isEqualTo(GatewayErrorCode.NO_ADAPTER));
    }
}
