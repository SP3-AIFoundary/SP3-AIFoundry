package com.sp3.foundry.platform.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sp3.foundry.platform.common.gcp.GcpProperties;
import com.sp3.foundry.platform.common.gcp.GoogleAccessTokenProvider;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class DocumentStorageSelectionTest {

    private final GcpProperties gcp = new GcpProperties("http://m", "http://s", "http://storage.test", Duration.ofMinutes(5), Duration.ofSeconds(5));

    private DocumentStorage select(Map<String, Object> props, boolean withTokens, String... profiles) {
        StandardEnvironment env = new StandardEnvironment();
        env.setActiveProfiles(profiles);
        env.getPropertySources().addFirst(new MapPropertySource("t", new HashMap<>(props)));
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        if (withTokens) beans.registerSingleton("tokens", (GoogleAccessTokenProvider) () -> "t");
        DocumentProperties dp = new DocumentProperties(null, null, null, (String) props.getOrDefault("sp3.documents.local-storage-dir", ""),
                null, null, null, null, null, null, null, null);
        return new DocumentConfig().documentStorage(dp, env, gcp, beans.getBeanProvider(GoogleAccessTokenProvider.class));
    }

    @Test
    void nothingConfiguredMeansUploadsAreRefused() {
        assertThat(select(Map.of(), false).available()).isFalse();
    }

    @Test
    void theBucketSelectsCloudStorageInTheCloudProfile() {
        assertThat(select(Map.of("sp3.documents.gcs-bucket", "acme-docs"), true, "cloud")).isInstanceOf(GcsDocumentStorage.class);
    }

    @Test
    void theBucketIsRefusedOutsideTheCloudProfileOrWithoutATokenProvider() {
        assertThatThrownBy(() -> select(Map.of("sp3.documents.gcs-bucket", "acme-docs"), true, "local")).hasMessageContaining("'cloud' profile");
        assertThatThrownBy(() -> select(Map.of("sp3.documents.gcs-bucket", "acme-docs"), false, "cloud")).hasMessageContaining("token provider");
    }

    @Test
    void bucketAndLocalFolderTogetherAreRefused() {
        assertThatThrownBy(() -> select(Map.of("sp3.documents.gcs-bucket", "acme-docs", "sp3.documents.local-storage-dir", "x"), true, "cloud"))
                .hasMessageContaining("not both");
    }

    @Test
    void localDiskStillWorksInTheLocalProfileOnly() {
        assertThat(select(Map.of("sp3.documents.local-storage-dir", "target/x"), false, "local")).isInstanceOf(LocalDiskDocumentStorage.class);
        assertThatThrownBy(() -> select(Map.of("sp3.documents.local-storage-dir", "target/x"), false, "cloud")).hasMessageContaining("'local' profile");
    }
}
