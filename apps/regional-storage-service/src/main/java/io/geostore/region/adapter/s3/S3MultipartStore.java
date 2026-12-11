package io.geostore.region.adapter.s3;

import io.geostore.region.application.boundary.MultipartStore;
import io.geostore.region.domain.model.MultipartSession;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

@Component
public class S3MultipartStore implements MultipartStore {
    private final S3Client s3Client;
    private final String bucket;

    public S3MultipartStore(
            S3Client s3Client,
            @Value("${S3_BUCKET}") String bucket
    ) {
        this.s3Client = s3Client;
        this.bucket = bucket;
    }

    public String open(String key) {
        // A process may have died after S3 allocated the upload, before the regional commit.
        for (var page : s3Client.listMultipartUploadsPaginator(request -> request.bucket(bucket).prefix(key))) {
            for (var upload : page.uploads()) {
                if (key.equals(upload.key())) {
                    return upload.uploadId();
                }
            }
        }
        return s3Client.createMultipartUpload(request -> request.bucket(bucket).key(key)).uploadId();
    }

    public String put(
            MultipartSession session,
            int number,
            Path payload,
            String checksum
    ) {
        String digest = Base64.getEncoder().encodeToString(HexFormat.of().parseHex(checksum));
        return s3Client.uploadPart(request -> request.bucket(bucket).key(session.physicalKey())
                        .uploadId(session.storeUploadId()).partNumber(number).checksumSHA256(digest),
                RequestBody.fromFile(payload)).eTag();
    }

    public boolean assembled(String key) {
        try {
            s3Client.headObject(request -> request.bucket(bucket).key(key));
            return true;
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return false;
            }
            throw e;
        }
    }

    public void complete(
            MultipartSession session,
            List<MultipartSession.Part> parts
    ) {
        var manifest = parts.stream().map(part -> CompletedPart.builder()
                .partNumber(part.number()).eTag(part.receipt()).build()).toList();
        s3Client.completeMultipartUpload(request -> request.bucket(bucket).key(session.physicalKey())
                .uploadId(session.storeUploadId()).multipartUpload(multipart -> multipart.parts(manifest)));
    }

    public InputStream read(String key) {
        return s3Client.getObject(request -> request.bucket(bucket).key(key));
    }

    public void abort(MultipartSession session) {
        for (var page : s3Client.listMultipartUploadsPaginator(request -> request.bucket(bucket)
                .prefix(session.physicalKey()))) {
            for (var upload : page.uploads()) {
                if (session.physicalKey().equals(upload.key())) {
                    try {
                        s3Client.abortMultipartUpload(request -> request.bucket(bucket).key(session.physicalKey())
                                .uploadId(upload.uploadId()));
                    } catch (S3Exception error) {
                        if (error.statusCode() != 404) {
                            throw error;
                        }
                    }
                }
            }
        }
    }
}
