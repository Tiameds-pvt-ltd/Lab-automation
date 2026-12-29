package tiameds.com.tiameds.services.lab;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import tiameds.com.tiameds.services.S3StorageService;

import java.time.Duration;

/**
 * S3 access for payment proofs. Unlike lab logos, these files are never handed out by their plain URL:
 * callers get a signed link that expires.
 */
@Slf4j
@Component
public class PaymentDocumentStorage {

    private final S3StorageService s3StorageService;
    private final String bucket;
    private final String region;
    private final long linkExpiryMinutes;
    private final AwsCredentialsProvider credentialsProvider;
    private volatile S3Presigner presigner;

    public PaymentDocumentStorage(
            S3StorageService s3StorageService,
            @Value("${aws.s3.bucket:}") String bucket,
            @Value("${aws.s3.region:}") String region,
            @Value("${aws.s3.presign-expiry-minutes:10}") long linkExpiryMinutes,
            @Value("${aws.s3.access-key:${AWS_ACCESS_KEY:}}") String accessKey,
            @Value("${aws.s3.secret-key:${AWS_SECRET_KEY:}}") String secretKey
    ) {
        this.s3StorageService = s3StorageService;
        this.bucket = bucket;
        this.region = region;
        this.linkExpiryMinutes = linkExpiryMinutes;
        this.credentialsProvider = (accessKey != null && !accessKey.isBlank() && secretKey != null && !secretKey.isBlank())
                ? StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey.trim(), secretKey.trim()))
                : DefaultCredentialsProvider.create();
    }

    public void upload(String key, byte[] content, String contentType) {
        s3StorageService.uploadObject(key, content, contentType);
    }

    /**
     * Signed GET link that displays the file inline in the browser.
     */
    public String viewUrl(String key, String fileName, String contentType) {
        GetObjectRequest request = GetObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .responseContentType(contentType)
                .responseContentDisposition("inline; filename=\"" + s3StorageService.sanitizeFileName(fileName) + "\"")
                .build();
        return presigner().presignGetObject(GetObjectPresignRequest.builder()
                        .signatureDuration(Duration.ofMinutes(linkExpiryMinutes))
                        .getObjectRequest(request)
                        .build())
                .url()
                .toString();
    }

    /**
     * Best-effort removal of an object whose database row could not be saved. Deletes by key, so it also works
     * when a CDN base URL is configured.
     */
    public void discard(String key) {
        try (S3Client client = S3Client.builder()
                .region(Region.of(region))
                .credentialsProvider(credentialsProvider)
                .build()) {
            client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
        } catch (Exception e) {
            log.warn("Could not delete orphaned payment document from S3, key={}: {}", key, e.getMessage());
        }
    }

    private S3Presigner presigner() {
        S3Presigner current = presigner;
        if (current == null) {
            synchronized (this) {
                current = presigner;
                if (current == null) {
                    if (bucket.isBlank() || region.isBlank()) {
                        throw new IllegalStateException("S3 bucket and region must be configured");
                    }
                    current = S3Presigner.builder()
                            .region(Region.of(region))
                            .credentialsProvider(credentialsProvider)
                            .build();
                    presigner = current;
                }
            }
        }
        return current;
    }

    @PreDestroy
    void close() {
        if (presigner != null) {
            presigner.close();
        }
    }
}
