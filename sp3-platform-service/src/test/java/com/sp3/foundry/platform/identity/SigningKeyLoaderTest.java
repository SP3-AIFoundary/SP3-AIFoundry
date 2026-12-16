package com.sp3.foundry.platform.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sp3.foundry.platform.identity.jwt.SigningKeyLoader;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SigningKeyLoaderTest {

    static String pem(int bits) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(bits);
        KeyPair pair = g.generateKeyPair();
        String body = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pair.getPrivate().getEncoded());
        return "-----BEGIN PRIVATE KEY-----\n" + body + "\n-----END PRIVATE KEY-----\n";
    }

    @Test
    @DisplayName("parses an RSA PKCS#8 PEM and derives the matching public key")
    void parses() throws Exception {
        var keys = SigningKeyLoader.parse(pem(2048));
        assertThat(keys.privateKey().getModulus()).isEqualTo(keys.publicKey().getModulus());
    }

    @Test
    @DisplayName("accepts literal \\n sequences as used in single-line environment variables")
    void literalNewlines() throws Exception {
        String oneLine = pem(2048).trim().replace("\n", "\\n");
        assertThat(SigningKeyLoader.parse(oneLine).publicKey()).isNotNull();
    }

    @Test
    @DisplayName("rejects empty, malformed, non-PKCS#8 and too-small keys without echoing the key")
    void rejects() throws Exception {
        assertThatThrownBy(() -> SigningKeyLoader.parse("")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> SigningKeyLoader.parse("not a key")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> SigningKeyLoader.parse("-----BEGIN RSA PRIVATE KEY-----\nabc\n-----END RSA PRIVATE KEY-----"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> SigningKeyLoader.parse(pem(1024))).hasMessageContaining("2048");
        assertThatThrownBy(() -> SigningKeyLoader.parse("-----BEGIN PRIVATE KEY-----\n!!!\n-----END PRIVATE KEY-----"))
                .isInstanceOf(IllegalStateException.class).hasMessageNotContaining("!!!");
    }
}
