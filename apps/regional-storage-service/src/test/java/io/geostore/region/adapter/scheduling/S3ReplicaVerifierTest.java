package io.geostore.region.adapter.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ChecksumType;
import software.amazon.awssdk.services.s3.model.HeadBucketResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.util.concurrent.atomic.AtomicInteger;

class S3ReplicaVerifierTest {
    @Test
    void aMissingObjectRequiresAHealthyBucketBeforeAndAfterTheCheck() {
        var calls = new AtomicInteger();
        S3Client s3 =
                mock(
                    S3Client.class,
                    call -> {
                            if (call.getMethod().getName().equals("headBucket")) {
                                calls.incrementAndGet();
                                return HeadBucketResponse.builder().build();
                            }
                            throw S3Exception.builder().statusCode(404).build();
                        }
                );
        assertThat(new S3ReplicaVerifier(
            s3,
            "regional"
        ).inspect(
            "immutable",
            12,
            "unused"
        ))
                .isEqualTo("MISSING_KEY");
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void permissionErrorsAndTimeoutsRemainInconclusive() {
        for (int status : new int[] {403, 500, 503}) {
            S3Client s3 =
                    mock(
                        S3Client.class,
                        call -> {
                                if (call.getMethod().getName().equals("headBucket"))
                                    return HeadBucketResponse.builder().build();
                                throw S3Exception.builder().statusCode(status).build();
                            }
                    );
            assertThatThrownBy(
                            () ->
                                    new S3ReplicaVerifier(
                                        s3,
                                        "regional"
                                    )
                                            .inspect(
                                                "immutable",
                                                12,
                                                "unused"
                                            ))
                    .isInstanceOf(S3Exception.class);
        }
    }

    @Test
    void comparesFullObjectChecksumsSeparatelyFromLength() {
        S3Client s3 =
                mock(
                    S3Client.class,
                    call -> {
                            if (call.getMethod().getName().equals("headBucket"))
                                return HeadBucketResponse.builder().build();
                            return HeadObjectResponse.builder()
                                    .contentLength(5L)
                                    .checksumType(ChecksumType.FULL_OBJECT)
                                    .checksumSHA256("different")
                                    .build();
                        }
                );
        var check = new S3ReplicaVerifier(
            s3,
            "regional"
        );
        assertThat(check.inspect(
            "immutable",
            10,
            "00"
        )).isEqualTo("LENGTH_MISMATCH");
        assertThat(check.inspect(
            "immutable",
            5,
            "00"
        )).isEqualTo("CHECKSUM_MISMATCH");
    }
}
