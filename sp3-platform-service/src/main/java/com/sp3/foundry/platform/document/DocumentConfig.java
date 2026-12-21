package com.sp3.foundry.platform.document;

import java.nio.file.Path;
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

    @Bean
    DocumentStorage documentStorage(DocumentProperties properties, Environment environment) {
        if (properties.localStorageDir().isEmpty()) {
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
