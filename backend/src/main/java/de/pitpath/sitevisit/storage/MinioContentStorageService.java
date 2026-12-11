package de.pitpath.sitevisit.storage;

import de.pitpath.sitevisit.config.ContentStorageProperties;
import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * S3 / Garage / MinIO storage adapter mirroring chrono's io.minio:minio + CONTENT_S3_* setup.
 */
@Service
@ConditionalOnProperty(name = "app.content-storage.mode", havingValue = "s3", matchIfMissing = true)
public class MinioContentStorageService implements ContentStorageService {

    private static final Logger log = LoggerFactory.getLogger(MinioContentStorageService.class);

    private final MinioClient minioClient;
    private final ContentStorageProperties properties;
    private volatile boolean bucketVerified = false;

    public MinioContentStorageService(ContentStorageProperties properties) {
        this.properties = properties;
        this.minioClient = MinioClient.builder()
                .endpoint(properties.endpoint())
                .region(properties.region())
                .credentials(properties.accessKey(), properties.secretKey())
                .build();
    }

    private void ensureBucket() {
        if (bucketVerified) return;
        synchronized (this) {
            if (bucketVerified) return;
            try {
                boolean exists = minioClient.bucketExists(BucketExistsArgs.builder()
                        .bucket(properties.bucket())
                        .build());
                if (!exists && properties.autoCreateBucket()) {
                    minioClient.makeBucket(MakeBucketArgs.builder()
                            .bucket(properties.bucket())
                            .region(properties.region())
                            .build());
                    log.info("Created S3 bucket {}", properties.bucket());
                }
                bucketVerified = true;
            } catch (Exception e) {
                throw new IllegalStateException("Failed to verify S3 bucket " + properties.bucket(), e);
            }
        }
    }

    @Override
    public void put(String key, byte[] content, String contentType) {
        ensureBucket();
        try (InputStream in = new ByteArrayInputStream(content)) {
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(properties.bucket())
                    .object(key)
                    .stream(in, content.length, -1)
                    .contentType(contentType != null ? contentType : "application/octet-stream")
                    .build());
        } catch (Exception e) {
            throw new IllegalStateException("Failed to upload object " + key + " to S3", e);
        }
    }

    @Override
    public byte[] get(String key) {
        ensureBucket();
        try (InputStream in = minioClient.getObject(GetObjectArgs.builder()
                .bucket(properties.bucket())
                .object(key)
                .build())) {
            return in.readAllBytes();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to download object " + key + " from S3", e);
        }
    }

    @Override
    public boolean exists(String key) {
        ensureBucket();
        try {
            minioClient.statObject(StatObjectArgs.builder()
                    .bucket(properties.bucket())
                    .object(key)
                    .build());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void delete(String key) {
        ensureBucket();
        try {
            minioClient.removeObject(RemoveObjectArgs.builder()
                    .bucket(properties.bucket())
                    .object(key)
                    .build());
        } catch (Exception e) {
            log.warn("Failed to delete S3 object {}: {}", key, e.getMessage());
        }
    }
}
