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
        Staged staged = objects.stage(new byte[] {1, 2, 3});
        var order = inOrder(db, s3);
        order.verify(db).update(contains("INSERT INTO private_audio_object"), eq(staged.key()), eq("test-private"));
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
                .stage(new byte[]{1})).hasMessage("AUDIO_STORAGE_ERROR");
    }
}
