package com.sp3.foundry.platform.aimodel.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sp3.foundry.platform.common.gcp.GcpException;
import com.sp3.foundry.platform.common.gcp.GcpProperties;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SecretManagerSecretResolverTest {

    private static final String REF = "projects/my-project-1/secrets/openai-key";

    private HttpServer server;
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> auth = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String value = "sk-test-value";
    private MutableClock clock;
    private SecretManagerSecretResolver resolver;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            calls.incrementAndGet();
            path.set(ex.getRequestURI().getRawPath());
            auth.set(ex.getRequestHeaders().getFirst("Authorization"));
            String json = "{\"name\":\"x\",\"payload\":{\"data\":\"" + Base64.getEncoder().encodeToString((value + "\n").getBytes(StandardCharsets.UTF_8)) + "\"}}";
            byte[] out = (status == 200 ? json : "{\"error\":\"leak-me\"}").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        GcpProperties props = new GcpProperties("x", "http://127.0.0.1:" + server.getAddress().getPort(), "x", Duration.ofMinutes(5), Duration.ofSeconds(5));
        clock = new MutableClock();
        resolver = new SecretManagerSecretResolver(props, () -> "test-token", clock);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void supportsOnlySecretManagerNames() {
        assertThat(resolver.supports(REF)).isTrue();
        assertThat(resolver.supports(REF + "/versions/3")).isTrue();
        assertThat(resolver.supports(REF + "/versions/latest")).isTrue();
        assertThat(resolver.supports("env:OPENAI_KEY")).isFalse();
        assertThat(resolver.supports("sk-plain-secret")).isFalse();
        assertThat(resolver.supports(null)).isFalse();
    }

    @Test
    void readsTheLatestVersionWithTheBearerTokenAndStripsTheNewline() {
        Credential c = resolver.resolve(REF);
        assertThat(c.reveal()).isEqualTo("sk-test-value");
        assertThat(c.toString()).doesNotContain("sk-test-value");
        assertThat(path.get()).isEqualTo("/v1/" + REF + "/versions/latest:access");
        assertThat(auth.get()).isEqualTo("Bearer test-token");
    }

    @Test
    void keepsAPinnedVersion() {
        resolver.resolve(REF + "/versions/7");
        assertThat(path.get()).isEqualTo("/v1/" + REF + "/versions/7:access");
    }

    @Test
    void cachesForTheTtlThenPicksUpARotatedValue() {
        resolver.resolve(REF);
        resolver.resolve(REF);
        assertThat(calls.get()).isEqualTo(1);
        value = "sk-rotated";
        clock.advance(Duration.ofMinutes(6));
        assertThat(resolver.resolve(REF).reveal()).isEqualTo("sk-rotated");
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void anyFailureIsSecretUnavailableAndNeverEchoesTheBody() {
        status = 403;
        assertThatThrownBy(() -> resolver.resolve(REF)).isInstanceOfSatisfying(GatewayException.class,
                e -> assertThat(e.code()).isEqualTo(GatewayErrorCode.SECRET_UNAVAILABLE)).hasMessageNotContaining("leak-me");
        SecretManagerSecretResolver noToken = new SecretManagerSecretResolver(
                new GcpProperties("x", "http://127.0.0.1:" + server.getAddress().getPort(), "x", Duration.ofMinutes(5), Duration.ofSeconds(5)),
                () -> { throw new GcpException("no token"); }, clock);
        assertThatThrownBy(() -> noToken.resolve(REF)).isInstanceOfSatisfying(GatewayException.class,
                e -> assertThat(e.code()).isEqualTo(GatewayErrorCode.SECRET_UNAVAILABLE));
        assertThatThrownBy(() -> resolver.resolve("env:X")).isInstanceOf(GatewayException.class);
    }
}
