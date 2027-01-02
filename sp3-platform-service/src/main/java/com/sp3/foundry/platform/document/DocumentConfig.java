package com.sp3.foundry.platform.document;

import com.sp3.foundry.platform.common.gcp.GcpProperties;
import com.sp3.foundry.platform.common.gcp.GoogleAccessTokenProvider;
import java.nio.file.Path;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.servlet.MultipartConfigFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.unit.DataSize;

/** Wiring of the document features: upload limit, storage adapter, scanner and the scheduler of the ingestion worker. */
@Configuration
@EnableScheduling
class DocumentConfig {

    /**
     * Spring Boot's default multipart limit is 1 MB. This bean replaces the auto-configured one, so the limit is the
     * configured maximum file size (25 MB by default). A larger part is rejected before it is read (413 FILE_TOO_LARGE).
     */
    @Bean
    jakarta.servlet.MultipartConfigElement multipartConfigElement(DocumentProperties properties) {
        MultipartConfigFactory factory = new MultipartConfigFactory();
        factory.setMaxFileSize(DataSize.ofBytes(properties.maxFileBytes()));
        factory.setMaxRequestSize(DataSize.ofBytes(properties.maxFileBytes() + 1024 * 1024));
        return factory.createMultipartConfig();
    }

    /**
     * Picks the storage adapter. {@code sp3.documents.gcs-bucket} selects Cloud Storage (EPIC-12, 'cloud' profile only);
     * {@code sp3.documents.local-storage-dir} selects the local disk ('local' profile only). Setting both is an error.
     */
    @Bean
    DocumentStorage documentStorage(DocumentProperties properties, Environment environment, GcpProperties gcp,
            ObjectProvider<GoogleAccessTokenProvider> tokens) {
        String bucket = environment.getProperty("sp3.documents.gcs-bucket", "").strip();
        boolean local = !properties.localStorageDir().isEmpty();
        if (!bucket.isEmpty() && local) {
            throw new IllegalStateException("Set either sp3.documents.gcs-bucket or sp3.documents.local-storage-dir, not both.");
        }
        if (!bucket.isEmpty()) {
            if (!environment.acceptsProfiles(Profiles.of("cloud"))) {
                throw new IllegalStateException("sp3.documents.gcs-bucket may only be used with the 'cloud' profile.");
            }
            GoogleAccessTokenProvider provider = tokens.getIfAvailable();
            if (provider == null) {
                throw new IllegalStateException("No Google access token provider is available for Cloud Storage.");
            }
            return new GcsDocumentStorage(bucket, gcp.storageUrl(), provider, gcp.requestTimeout());
        }
        if (!local) {
            return new UnconfiguredDocumentStorage();
        }
        if (!environment.acceptsProfiles(Profiles.of("local"))) {
            throw new IllegalStateException("sp3.documents.local-storage-dir is for developer machines and may only be used with the 'local' profile.");
        }
        return new LocalDiskDocumentStorage(Path.of(properties.localStorageDir()));
    }

    @Bean
    MalwareScanner malwareScanner() {
        return new NoOpMalwareScanner();
    }
}
