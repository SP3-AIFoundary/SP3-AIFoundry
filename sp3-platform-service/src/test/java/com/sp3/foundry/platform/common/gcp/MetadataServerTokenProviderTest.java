package com.sp3.foundry.platform.common.gcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class MetadataServerTokenProviderTest {

    private HttpServer server;
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<String> flavor = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String body = "{\"access_token\":\"tok-1\",\"expires_in\":3600,\"token_type\":\"Bearer\"}";

    private GcpProperties start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", ex -> {
            calls.incrementAndGet();
            flavor.set(ex.getRequestHeaders().getFirst("Metadata-Flavor"));
            byte[] out = body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        return new GcpProperties("http://127.0.0.1:" + server.getAddress().getPort() + "/token", "x", "x", Duration.ofMinutes(5), Duration.ofSeconds(5));
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    private static Clock at(Instant instant) {
        return Clock.fixed(instant, ZoneOffset.UTC);
    }

    @Test
    void asksWithTheMetadataHeaderAndCachesUntilShortlyBeforeExpiry() throws Exception {
        GcpProperties props = start();
        Instant t0 = Instant.parse("2027-01-01T00:00:00Z");
        MetadataServerTokenProvider early = new MetadataServerTokenProvider(props, at(t0));
        assertThat(early.token()).isEqualTo("tok-1");
        assertThat(early.token()).isEqualTo("tok-1");
        assertThat(calls.get()).isEqualTo(1);
        assertThat(flavor.get()).isEqualTo("Google");

        // a provider whose clock moves: build it on a mutable clock
        Instant[] now = {t0};
        Clock moving = new Clock() {
            public ZoneOffset getZone() { return ZoneOffset.UTC; }
            public Clock withZone(java.time.ZoneId z) { return this; }
            public Instant instant() { return now[0]; }
        };
        MetadataServerTokenProvider provider = new MetadataServerTokenProvider(props, moving);
        calls.set(0);
        provider.token();
        now[0] = t0.plusSeconds(3600 - 120);
        provider.token();
        assertThat(calls.get()).isEqualTo(1);
        now[0] = t0.plusSeconds(3600 - 30);
        provider.token();
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void failuresDoNotRevealAnything() throws Exception {
        GcpProperties props = start();
        status = 403;
        body = "secret-looking-body";
        MetadataServerTokenProvider provider = new MetadataServerTokenProvider(props, at(Instant.now()));
        assertThatThrownBy(provider::token).isInstanceOf(GcpException.class).hasMessageContaining("403").hasMessageNotContaining("secret-looking");
        status = 200;
        body = "{\"expires_in\":3600}";
        assertThatThrownBy(provider::token).isInstanceOf(GcpException.class);
    }
}
