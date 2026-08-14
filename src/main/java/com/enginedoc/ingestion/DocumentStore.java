package com.enginedoc.ingestion;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.*;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Source of documents. Backed by S3, or a local directory when running without
 * AWS — so the pipeline is exercisable end to end with no credentials.
 */
@Component
public class DocumentStore {

    private static final Logger log = LoggerFactory.getLogger(DocumentStore.class);

    private final String mode;
    private final String bucket;
    private final Path localDir;
    private final S3Client s3;

    public DocumentStore(
            @Value("${enginedoc.storage.mode:local}") String mode,
            @Value("${enginedoc.storage.bucket:enginedoc-docs}") String bucket,
            @Value("${enginedoc.storage.local-dir:./sample-docs}") String localDir,
            @Value("${enginedoc.storage.endpoint:}") String endpoint,
            @Value("${enginedoc.storage.region:ap-south-1}") String region) {
        this.mode = mode;
        this.bucket = bucket;
        this.localDir = Path.of(localDir);
        this.s3 = "s3".equals(mode) ? buildClient(endpoint, region) : null;
        log.info("DocumentStore mode={} {}", mode, "s3".equals(mode) ? "bucket=" + bucket : "dir=" + localDir);
    }

    private S3Client buildClient(String endpoint, String region) {
        var builder = S3Client.builder().region(Region.of(region));
        if (!endpoint.isBlank()) {
            // LocalStack / MinIO: path-style addressing, dummy credentials.
            builder.endpointOverride(URI.create(endpoint))
                   .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                   .credentialsProvider(StaticCredentialsProvider.create(
                           AwsBasicCredentials.create("test", "test")));
        }
        return builder.build();
    }

    public List<String> listKeys() {
        if ("s3".equals(mode)) {
            return s3.listObjectsV2(ListObjectsV2Request.builder().bucket(bucket).build())
                     .contents().stream().map(S3Object::key).toList();
        }
        try (var stream = Files.list(localDir)) {
            return stream.filter(Files::isRegularFile)
                         .map(p -> p.getFileName().toString())
                         .sorted().toList();
        } catch (Exception e) {
            throw new StorageException("Listing local dir failed: " + localDir, e);
        }
    }

    public byte[] read(String key) {
        if ("s3".equals(mode)) {
            return s3.getObjectAsBytes(
                    GetObjectRequest.builder().bucket(bucket).key(key).build()).asByteArray();
        }
        try {
            return Files.readAllBytes(localDir.resolve(key));
        } catch (Exception e) {
            throw new StorageException("Reading " + key + " failed", e);
        }
    }

    public String uriFor(String key) {
        return "s3".equals(mode) ? "s3://" + bucket + "/" + key : "file://" + localDir.resolve(key);
    }

    public void ensureBucket() {
        if (!"s3".equals(mode)) return;
        try {
            s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
        } catch (NoSuchBucketException e) {
            s3.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
            log.info("Created bucket {}", bucket);
        }
    }

    public void put(String key, byte[] content) {
        if (!"s3".equals(mode)) return;
        s3.putObject(PutObjectRequest.builder().bucket(bucket).key(key).build(),
                RequestBody.fromBytes(content));
    }

    public static class StorageException extends RuntimeException {
        public StorageException(String m, Throwable c) { super(m, c); }
    }
}
