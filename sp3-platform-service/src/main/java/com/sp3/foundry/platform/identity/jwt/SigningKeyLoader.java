package com.sp3.foundry.platform.identity.jwt;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

/**
 * Loads the RSA signing key (PKCS#8 PEM) from the environment. The key is never part of the repository or of
 * application configuration files, and is never logged.
 */
public final class SigningKeyLoader {

    /** Private key plus the public key derived from it. */
    public record Keys(RSAPrivateCrtKey privateKey, RSAPublicKey publicKey) {}

    private SigningKeyLoader() {}

    public static Keys load(Environment env) {
        String file = env.getProperty(IdentityKeyCondition.KEY_FILE);
        String pem;
        if (StringUtils.hasText(file)) {
            try {
                pem = Files.readString(Path.of(file.trim()), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException("The signing key file named by " + IdentityKeyCondition.KEY_FILE
                        + " could not be read.", e);
            }
        } else {
            pem = env.getProperty(IdentityKeyCondition.KEY_PEM, "");
        }
        return parse(pem);
    }

    /** Accepts an unencrypted PKCS#8 PEM ("BEGIN PRIVATE KEY"). Literal "\n" sequences are accepted for env vars. */
    public static Keys parse(String pem) {
        if (pem == null || pem.isBlank()) {
            throw new IllegalStateException("The signing key is empty.");
        }
        String normalised = pem.replace("\\n", "\n");
        if (!normalised.contains("BEGIN PRIVATE KEY")) {
            throw new IllegalStateException("The signing key must be an unencrypted PKCS#8 PEM (BEGIN PRIVATE KEY).");
        }
        String base64 = normalised
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        try {
            KeyFactory factory = KeyFactory.getInstance("RSA");
            var key = factory.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
            if (!(key instanceof RSAPrivateCrtKey crt)) {
                throw new IllegalStateException("The signing key must be an RSA key with CRT parameters.");
            }
            if (crt.getModulus().bitLength() < 2048) {
                throw new IllegalStateException("The RSA signing key must be at least 2048 bits.");
            }
            RSAPublicKey pub = (RSAPublicKey) factory.generatePublic(
                    new RSAPublicKeySpec(crt.getModulus(), crt.getPublicExponent()));
            return new Keys(crt, pub);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("The signing key could not be parsed.", e);
        }
    }
}
