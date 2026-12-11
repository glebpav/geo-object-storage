package io.geostore.region.contract;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.geostore.region.adapter.persistence.*;
import io.geostore.region.adapter.s3.*;
import io.geostore.region.application.boundary.*;
import io.geostore.region.application.usecase.multipart.*;
import io.geostore.region.application.usecase.upload.CleanAbandonedUploadsUseCase;
import io.geostore.region.application.usecase.upload.PublishVerifiedUploadUseCase;
import io.geostore.region.config.RegionalProcessRun;
import io.geostore.region.domain.model.*;
import io.geostore.region.domain.model.UploadRejected;

import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/** Run against the isolated compose stack with deploy/compose/verify-regional.sh. */
@EnabledIfEnvironmentVariable(named = "GEO_CONTRACT_JDBC", matches = ".+")
class RegionalMultipartContractTest {
    @Configuration
    @EnableTransactionManagement
    static class Transactions {}

    @org.junit.jupiter.api.io.TempDir
    Path temporaryDirectory;

    private AnnotationConfigApplicationContext context;
    private S3Client client;
    private MultipartSessions sessions;
    private UploadJournal journal;
    private MultipartStore store;
    private ObjectStore objectStore;
    private final AccessRules access = (bucket,subject,action) -> {};
    private final String bucket = "physical-objects";
    private final Upload upload = new Upload(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),
            "tests/file",null,"application/octet-stream");

    @BeforeEach
    void connect() throws Exception {
        var data = new DriverManagerDataSource(System.getenv("GEO_CONTRACT_JDBC"),"geo_app",
                Files.readString(Path.of(System.getenv("GEO_CONTRACT_DB_PASSWORD_FILE"))).strip());
        var migrations = new SpringLiquibase();
        migrations.setDataSource(data);
        migrations.setChangeLog("classpath:db/changelog/db.changelog-master.yaml");
        migrations.afterPropertiesSet();
        context = new AnnotationConfigApplicationContext();
        context.register(Transactions.class);
        context.registerBean(DataSource.class, () -> data);
        context.registerBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(data));
        context.registerBean(JdbcClient.class, () -> JdbcClient.create(data));
        var regionalProcessRun = new RegionalProcessRun(temporaryDirectory.resolve("run"));
        context.registerBean(
            RegionalProcessRun.class,
            () -> regionalProcessRun
        );
        context.register(
            JdbcUploadJournal.class,
            JdbcMultipartSessions.class
        );
        context.refresh();
        sessions = context.getBean(MultipartSessions.class);
        journal = context.getBean(UploadJournal.class);
        client = S3Client.builder().endpointOverride(URI.create(System.getenv("GEO_CONTRACT_S3")))
                .region(Region.US_EAST_1).forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("region-a",
                        Files.readString(Path.of(System.getenv("GEO_CONTRACT_STORE_SECRET_FILE"))).strip()))).build();
        store = new S3MultipartStore(client,bucket);
        objectStore = new S3ObjectStore(client,bucket);
    }

    @AfterEach
    void disconnect() {
        if (context != null) { context.close(); }
        if (client != null) { client.close(); }
    }

    @Test
    void retriesPartsOnAnotherInstanceAndRecoversLostAssemblyResponse() throws Exception {
        byte[] first = new byte[5*1024*1024];
        new Random(42).nextBytes(first);
        byte[] last = {17,3};
        var content = new ByteArrayOutputStream();
        content.write(first);
        content.write(last);
        var manifest = new MultipartSession.Manifest(UUID.randomUUID(),content.size(),first.length,hash(content.toByteArray()));
        var open = new OpenMultipartUseCase(access,sessions,store);
        UUID id = open.execute(upload,manifest);
        assertThat(open.execute(upload,manifest)).isEqualTo(id);
        var key = new MultipartSession.Key(upload.bucketId(),upload.ownerId(),id);
        var b1 = new UploadPartUseCase(access,sessions,store);
        var b2 = new UploadPartUseCase(access,sessions,new S3MultipartStore(client,bucket));
        b1.execute(key,1,hash(first),first.length,new ByteArrayInputStream(first));
        var status = new MultipartStatusUseCase(sessions).execute(key);
        assertThat(status.parts()).containsExactly(new MultipartStatusUseCase.Part(1,hash(first)));
        b2.execute(key,1,hash(first),first.length,new ByteArrayInputStream(first));
        b2.execute(key,2,hash(last),last.length,new ByteArrayInputStream(last));
        byte[] changed = {0,0};
        assertThatThrownBy(() -> b1.execute(key,2,hash(changed),2,new ByteArrayInputStream(changed)))
                .isInstanceOfSatisfying(
                    UploadRejected.class,
                    error -> assertThat(error.reason()).isEqualTo(UploadRejected.Reason.SESSION_CONFLICT)
                );

        var publisher = mock(ReplicaPublisher.class);
        var publish = new PublishVerifiedUploadUseCase(publisher,journal,objectStore);
        var lostResponse = spy(store);
        doAnswer(invocation -> {
            store.complete(invocation.getArgument(0),invocation.getArgument(1));
            throw new IllegalStateException("lost S3 response");
        }).when(lostResponse).complete(any(),anyList());
        var firstComplete = new CompleteMultipartUseCase(sessions,lostResponse,journal,publish);
        assertThatThrownBy(() -> firstComplete.execute(key)).hasMessage("lost S3 response");
        verifyNoInteractions(publisher);
        assertThat(new MultipartStatusUseCase(sessions).execute(key).status()).isEqualTo("ASSEMBLING");
        assertThatThrownBy(() -> new AbortMultipartUseCase(store,sessions,objectStore,journal).execute(key))
                .isInstanceOfSatisfying(
                    UploadRejected.class,
                    error -> assertThat(error.reason()).isEqualTo(UploadRejected.Reason.SESSION_CONFLICT)
                );
        var receipt = new WriteResult(upload.operationId(),UUID.randomUUID(),"SUCCEEDED",null,null,id);
        when(publisher.publish(any())).thenThrow(new IllegalStateException("lost central response")).thenReturn(receipt);
        var retry = new CompleteMultipartUseCase(sessions,store,journal,publish);
        assertThatThrownBy(() -> retry.execute(key)).hasMessage("lost central response");
        assertThat(new MultipartStatusUseCase(sessions).execute(key).status()).isEqualTo("VERIFIED");
        assertThat(retry.execute(key)).isEqualTo(receipt);
        assertThat(retry.execute(key)).isEqualTo(receipt);
        try (var bytes = store.read("representations/"+id)) {
            assertThat(bytes.readAllBytes()).isEqualTo(content.toByteArray());
        }
    }

    @Test
    void wrongWholeChecksumNeverPublishesAndCanBeSafelyCleaned() throws Exception {
        byte[] data = {1,2,3};
        var manifest = new MultipartSession.Manifest(UUID.randomUUID(),3,8,hash(new byte[]{0}));
        var key = new MultipartSession.Key(upload.bucketId(),upload.ownerId(),
                new OpenMultipartUseCase(access,sessions,store).execute(upload,manifest));
        new UploadPartUseCase(access,sessions,store).execute(key,1,hash(data),3,new ByteArrayInputStream(data));
        var publish = mock(PublishVerifiedUploadUseCase.class);
        assertThatThrownBy(() -> new CompleteMultipartUseCase(sessions,store,journal,publish).execute(key))
                .isInstanceOfSatisfying(
                    UploadRejected.class,
                    error -> assertThat(error.reason()).isEqualTo(UploadRejected.Reason.ASSEMBLED_CHECKSUM_MISMATCH)
                );
        verifyNoInteractions(publish);
        assertThat(new MultipartStatusUseCase(sessions).execute(key).status()).isEqualTo("INVALID");
        new AbortMultipartUseCase(store,sessions,objectStore,journal).execute(key);
        assertThat(store.assembled("representations/"+key.sessionId())).isFalse();
    }

    @Test
    void stoppedPutIsCleanedAfterS3WriteWhileLiveAndMultipartAttemptsSurvive() throws Exception {
        var jdbcClient = context.getBean(JdbcClient.class);
        var deadRun = context.getBean(RegionalProcessRun.class);
        var liveJournal = new JdbcUploadJournal(
            jdbcClient,
            new RegionalProcessRun(temporaryDirectory.resolve("live-run"))
        );
        byte[] content = {1, 2, 3};
        Path source = Files.write(
            temporaryDirectory.resolve("content"),
            content
        );
        UUID interrupted = UUID.randomUUID();
        String abandonedKey = "representations/" + interrupted;
        journal.begin(
            interrupted,
            abandonedKey,
            upload
        );
        objectStore.putVerified(
            abandonedKey,
            source,
            content.length,
            hash(content)
        );
        UUID live = UUID.randomUUID();
        String liveKey = "representations/" + live;
        liveJournal.begin(
            live,
            liveKey,
            upload
        );
        objectStore.putVerified(
            liveKey,
            source,
            content.length,
            hash(content)
        );
        var manifest = new MultipartSession.Manifest(
            UUID.randomUUID(),
            content.length,
            8,
            hash(content)
        );
        UUID multipart = new OpenMultipartUseCase(
            access,
            sessions,
            store
        ).execute(
            upload,
            manifest
        );
        jdbcClient.sql("UPDATE local_representation SET retry_after=now() WHERE id IN (?,?,?)").params(
            interrupted,
            live,
            multipart
        ).update();
        var cleanup = new CleanAbandonedUploadsUseCase(
            journal,
            objectStore
        );
        cleanup.execute();
        assertThat(store.assembled(abandonedKey)).isTrue();

        jdbcClient.sql("INSERT INTO stopped_upload_run VALUES (?)").param(deadRun.id()).update();
        var unavailable = mock(ObjectStore.class);
        doThrow(new IllegalStateException("S3 unavailable")).when(unavailable).remove(abandonedKey);
        new CleanAbandonedUploadsUseCase(
            journal,
            unavailable
        ).execute();
        assertThat(jdbcClient.sql("SELECT state FROM local_representation WHERE id=?").param(interrupted)
                .query(String.class).single()).isEqualTo("ABANDONED");
        jdbcClient.sql("UPDATE local_representation SET retry_after=now() WHERE id=?").param(interrupted).update();
        cleanup.execute();
        cleanup.execute();
        assertThat(store.assembled(abandonedKey)).isFalse();
        assertThat(store.assembled(liveKey)).isTrue();
        assertThat(jdbcClient.sql("SELECT state FROM local_representation WHERE id=?").param(interrupted)
                .query(String.class).single()).isEqualTo("DISCARDED");
        assertThat(jdbcClient.sql("SELECT state FROM local_representation WHERE id=?").param(multipart)
                .query(String.class).single()).isEqualTo("RECEIVING");
        objectStore.remove(liveKey);
        new AbortMultipartUseCase(
            store,
            sessions,
            objectStore,
            journal
        ).execute(new MultipartSession.Key(
            upload.bucketId(),
            upload.ownerId(),
            multipart
        ));
    }

    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
