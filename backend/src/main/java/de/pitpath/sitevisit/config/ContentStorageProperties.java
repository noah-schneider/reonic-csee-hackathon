package de.pitpath.sitevisit.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.content-storage")
public record ContentStorageProperties(
        String mode,
        String endpoint,
        String region,
        String bucket,
        String accessKey,
        String secretKey,
        String localDir,
        boolean autoCreateBucket
) {
    public ContentStorageProperties {
        mode = (mode == null || mode.isBlank()) ? "s3" : mode;
        endpoint = (endpoint == null || endpoint.isBlank()) ? "http://localhost:9000" : endpoint;
        region = (region == null || region.isBlank()) ? "us-east-1" : region;
        bucket = (bucket == null || bucket.isBlank()) ? "site-visits" : bucket;
        localDir = (localDir == null || localDir.isBlank()) ? "./data/storage" : localDir;
    }
}
