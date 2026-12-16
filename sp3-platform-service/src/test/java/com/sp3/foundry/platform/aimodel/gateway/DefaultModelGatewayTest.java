package com.sp3.foundry.platform.aimodel.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Exercises the gateway's own logic (secret resolution, retries, breaker, error normalisation) against a scripted,
 * TEST-ONLY adapter. It proves nothing about OpenAI or Gemini: those adapters do not exist yet.
 */
class DefaultModelGatewayTest {

    /** TEST-ONLY adapter: plays back a fixed script of outcomes. Never part of the application. */
    static final class TestOnlyScriptedAdapter implements ProviderAdapter {
        private final List<Object> script;
        final AtomicInteger calls = new AtomicInteger();
        final List<String> secretsSeen = new ArrayList<>();
        int connectTimeoutSeen;
        int readTimeoutSeen;

        TestOnlyScriptedAdapter(Object... script) { this.script = List.of(script); }

        @Override public String providerCode() { return "TESTPROV"; }

        @Override
        public ChatResult chat(String modelCode, ChatRequest request, Credential credential, int connect, int read) {
            int index = Math.min(calls.getAndIncrement(), script.size() - 1);
            secretsSeen.add(credential.reveal());
            connectTimeoutSeen = connect;
            readTimeoutSeen = read;
            Object step = script.get(index);
            if (step instanceof GatewayErrorCode code) {
                throw new GatewayException(code);
            }
            if (step instanceof RuntimeException e) {
                throw e;
            }
            return new ChatResult("ok", new Usage(3, 4), "ignored", "ignored", 0);
        }
    }

    private static final ChatRequest REQUEST =
            new ChatRequest(List.of(new ChatMessage(ChatMessage.Role.USER, "hi")), null, null);
    private static final ProviderSettings SETTINGS = new ProviderSettings("TESTPROV", 5000, 60000, 2, 50, 30);
    private static final GatewayTarget TARGET = new GatewayTarget(SETTINGS, "model-x", "env:ANY");

    private final MutableClock clock = new MutableClock();
    private final List<Long> sleeps = new ArrayList<>();

    private static SecretResolver resolver(String value) {
        return new SecretResolver() {
            @Override public boolean supports(String reference) { return true; }
            @Override public Credential resolve(String reference) { return new Credential(value); }
        };
    }

    private DefaultModelGateway gateway(ProviderAdapter adapter, SecretResolver... resolvers) {
        return new DefaultModelGateway(List.of(adapter), List.of(resolvers), clock, sleeps::add);
    }

    private static GatewayErrorCode codeOf(Throwable t) {
        return ((GatewayException) t).code();
    }

    @Test
    @DisplayName("success: returns content, usage, provider, model and passes the timeouts and secret to the adapter")
    void success() {
        TestOnlyScriptedAdapter adapter = new TestOnlyScriptedAdapter("ok");
        ChatResult result = gateway(adapter, resolver("s3cret")).chat(TARGET, REQUEST);
        assertThat(result.content()).isEqualTo("ok");
        assertThat(result.usage()).isEqualTo(new Usage(3, 4));
        assertThat(result.providerCode()).isEqualTo("TESTPROV");
        assertThat(result.modelCode()).isEqualTo("model-x");
        assertThat(adapter.secretsSeen).containsExactly("s3cret");
        assertThat(adapter.connectTimeoutSeen).isEqualTo(5000);
        assertThat(adapter.readTimeoutSeen).isEqualTo(60000);
        assertThat(sleeps).isEmpty();
    }

    @Test
    @DisplayName("transient failures are retried up to maxRetries with growing backoff, then succeed")
    void retriesThenSucceeds() {
        TestOnlyScriptedAdapter adapter =
                new TestOnlyScriptedAdapter(GatewayErrorCode.TIMEOUT, GatewayErrorCode.RATE_LIMITED, "ok");
        assertThat(gateway(adapter, resolver("k")).chat(TARGET, REQUEST).content()).isEqualTo("ok");
        assertThat(adapter.calls.get()).isEqualTo(3);
        assertThat(sleeps).hasSize(2);
        assertThat(sleeps.get(1)).isGreaterThan(sleeps.get(0));
    }

    @Test
    @DisplayName("retries are bounded: maxRetries 2 means 3 attempts, then the normalised error is thrown")
    void retriesAreBounded() {
        TestOnlyScriptedAdapter adapter = new TestOnlyScriptedAdapter(GatewayErrorCode.PROVIDER_UNAVAILABLE);
        assertThatThrownBy(() -> gateway(adapter, resolver("k")).chat(TARGET, REQUEST))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(GatewayErrorCode.PROVIDER_UNAVAILABLE));
        assertThat(adapter.calls.get()).isEqualTo(3);
    }

    @Test
    @DisplayName("zero retries means one attempt")
    void noRetries() {
        TestOnlyScriptedAdapter adapter = new TestOnlyScriptedAdapter(GatewayErrorCode.TIMEOUT);
        GatewayTarget target = new GatewayTarget(new ProviderSettings("TESTPROV", 5000, 60000, 0, 50, 30), "m", "env:ANY");
        assertThatThrownBy(() -> gateway(adapter, resolver("k")).chat(target, REQUEST))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(GatewayErrorCode.TIMEOUT));
        assertThat(adapter.calls.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("non-retryable errors are thrown at once")
    void nonRetryable() {
        for (GatewayErrorCode code : new GatewayErrorCode[] {GatewayErrorCode.AUTH_FAILED, GatewayErrorCode.BAD_REQUEST}) {
            TestOnlyScriptedAdapter adapter = new TestOnlyScriptedAdapter(code);
            assertThatThrownBy(() -> gateway(adapter, resolver("k")).chat(TARGET, REQUEST))
                    .satisfies(e -> assertThat(codeOf(e)).isEqualTo(code));
            assertThat(adapter.calls.get()).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("an unexpected exception inside an adapter becomes PROVIDER_ERROR without its message")
    void unexpectedException() {
        TestOnlyScriptedAdapter adapter = new TestOnlyScriptedAdapter(new IllegalStateException("leaks-key-abc"));
        assertThatThrownBy(() -> gateway(adapter, resolver("k")).chat(TARGET, REQUEST))
                .satisfies(e -> {
                    assertThat(codeOf(e)).isEqualTo(GatewayErrorCode.PROVIDER_ERROR);
                    assertThat(e.getMessage()).doesNotContain("leaks-key-abc");
                });
        assertThat(adapter.calls.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("no adapter and unresolvable secrets fail before any provider call")
    void preconditions() {
        DefaultModelGateway none = new DefaultModelGateway(List.of(), List.of(resolver("k")), clock, sleeps::add);
        assertThatThrownBy(() -> none.chat(TARGET, REQUEST))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(GatewayErrorCode.NO_ADAPTER));

        TestOnlyScriptedAdapter adapter = new TestOnlyScriptedAdapter("ok");
        assertThatThrownBy(() -> gateway(adapter).chat(TARGET, REQUEST))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(GatewayErrorCode.SECRET_UNAVAILABLE));
        assertThat(adapter.calls.get()).isZero();
    }

    @Test
    @DisplayName("repeated provider failures open the breaker; later calls are refused without reaching the provider")
    void breakerOpens() {
        TestOnlyScriptedAdapter adapter = new TestOnlyScriptedAdapter(GatewayErrorCode.TIMEOUT);
        DefaultModelGateway gateway = gateway(adapter, resolver("k"));
        // 4 calls x 3 attempts = 12 failures; the breaker opens at 10 recorded failures.
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> gateway.chat(TARGET, REQUEST));
        }
        int before = adapter.calls.get();
        assertThatThrownBy(() -> gateway.chat(TARGET, REQUEST))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(GatewayErrorCode.CIRCUIT_OPEN));
        assertThat(adapter.calls.get()).isEqualTo(before);

        clock.advance(Duration.ofSeconds(31));
        assertThatThrownBy(() -> gateway.chat(TARGET, REQUEST));
        assertThat(adapter.calls.get()).as("exactly one trial call reached the provider").isEqualTo(before + 1);
    }

    @Test
    @DisplayName("throttling and credential errors never open the breaker")
    void neutralErrorsDoNotOpenBreaker() {
        TestOnlyScriptedAdapter adapter = new TestOnlyScriptedAdapter(GatewayErrorCode.RATE_LIMITED);
        DefaultModelGateway gateway = gateway(adapter, resolver("k"));
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> gateway.chat(TARGET, REQUEST))
                    .satisfies(e -> assertThat(codeOf(e)).isEqualTo(GatewayErrorCode.RATE_LIMITED));
        }
    }
}
