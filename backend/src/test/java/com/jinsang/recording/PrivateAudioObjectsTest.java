package com.jinsang.recording;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.jinsang.recording.PrivateAudioObjects.Staged;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.core.sync.RequestBody;

class PrivateAudioObjectsTest {
    @Test
    void tracksBeforeUploadAndRejectsUnattachedReads() {
        var db = mock(JdbcTemplate.class);
        var s3 = mock(S3Client.class);
        var objects = new PrivateAudioObjects(db, "test-private", s3);
        String key = java.util.UUID.randomUUID().toString();
        objects.reserve(key, 1L, "request");
        Staged staged = objects.stage(key, new byte[] {1, 2, 3});
        var order = inOrder(db, s3);
        order.verify(db).update(contains("INSERT INTO private_audio_object"), eq(staged.key()), eq("test-private"), eq(1L), eq("request"));
        order.verify(s3).putObject(any(PutObjectRequest.class), any(RequestBody.class));
        assertThat(staged.digest()).hasSize(64);
        assertThatThrownBy(() -> objects.read(staged.key(), 0, 3)).isInstanceOf(RecordFailure.class);
        verifyNoMoreInteractions(s3);
    }

    @Test
    void failedPutNeverFallsBackToDatabase() {
        var s3 = mock(S3Client.class);
        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenThrow(new IllegalStateException());
        assertThatThrownBy(() -> new PrivateAudioObjects(mock(JdbcTemplate.class), "test-private", s3)
                .stage(java.util.UUID.randomUUID().toString(), new byte[]{1})).hasMessage("AUDIO_STORAGE_ERROR");
    }

    @Test
    void onlyExplicitMissingObjectOrSuccessfulDeleteCompletesCleanup() {
        for (String reason : new String[]{"NoSuchKey", "NoSuchBucket", "Unknown", "AccessDenied", "Network"}) {
            var db = mock(JdbcTemplate.class);
            var s3 = mock(S3Client.class);
            var objects = new PrivateAudioObjects(db, "test-private", s3);
            String key = java.util.UUID.randomUUID().toString();
            when(db.queryForList(contains("SELECT object_key"), eq(String.class), eq("test-private")))
                    .thenReturn(java.util.List.of(key));
            when(db.update(contains("UPDATE private_audio_object"), eq(key))).thenReturn(1);
            RuntimeException failure = "Network".equals(reason)
                    ? software.amazon.awssdk.core.exception.SdkClientException.create("synthetic")
                    : S3Exception.builder().statusCode("AccessDenied".equals(reason) ? 403 : 404)
                            .awsErrorDetails(software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder()
                                    .errorCode(reason).build()).build();
            when(s3.deleteObject(any(DeleteObjectRequest.class))).thenThrow(failure)
                    .thenReturn(DeleteObjectResponse.builder().build());
            objects.clean();
            if (!"NoSuchKey".equals(reason)) {
                verify(db, never()).update(startsWith("DELETE FROM"), eq(key));
                objects.clean(); // The database has returned the row as due again.
            }
            verify(db).update(startsWith("DELETE FROM"), eq(key));
        }
    }
}
