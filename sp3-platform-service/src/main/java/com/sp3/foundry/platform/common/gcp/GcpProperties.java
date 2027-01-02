package com.sp3.foundry.platform.common.gcp;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Where the service finds Google Cloud APIs (EPIC-12). The defaults are the public Google endpoints and the metadata server that
 * Cloud Run provides; other values exist so tests can point the adapters at a fake server. Nothing here is a secret.
 *
 * @param metadataTokenUrl  token endpoint of the metadata server (the service account of the Cloud Run service)
 * @param secretManagerUrl  base URL of the Secret Manager API
 * @param storageUrl        base URL of the Cloud Storage JSON API
 * @param secretCacheTtl    how long a resolved secret value stays in memory (rotation is picked up after this time)
 * @param requestTimeout    timeout of each call to a Google API
 */
@ConfigurationProperties(prefix = "sp3.gcp")
public record GcpProperties(
        @DefaultValue("http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token") String metadataTokenUrl,
        @DefaultValue("https://secretmanager.googleapis.com") String secretManagerUrl,
        @DefaultValue("https://storage.googleapis.com") String storageUrl,
        @DefaultValue("PT5M") Duration secretCacheTtl,
        @DefaultValue("PT30S") Duration requestTimeout) {}
