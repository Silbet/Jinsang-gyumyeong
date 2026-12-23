package com.jinsang.recording;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.analysis.Judgment;
import com.jinsang.analysis.JudgmentClient;
import com.jinsang.testing.IsolatedTestDatabase;
import com.jinsang.transcript.Speaker;
import com.jinsang.transcript.stt.SttClient;
import com.jinsang.transcript.stt.SttException;
import com.jinsang.transcript.stt.SttTranscription;
import com.jinsang.transcript.stt.SttUtterance;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"mysql-it", "worker-it"})
@EnabledIfEnvironmentVariable(named = "JG_MYSQL_IT_PORT", matches = "(?s).*")
class RecordingMySqlTest {
    private static final String BASE = "/api/v1/records";
    private static final String HEADER = "X-Jinsang-Request";
    private static final byte[] AUDIO = "OggS\0OpusHead-synthetic-test".getBytes(StandardCharsets.US_ASCII);
    private static final String REVIEW = """
            {"employeeSpeaker":"A","userSpeaker":"B","contextRedacted":"가상 상황",
             "turns":[{"speaker":"A","redactedText":"[가림]으로 접수했어요.","origin":"CORRECTED","maskMode":"MANUAL"},
                      {"speaker":"B","redactedText":"확인해 주세요.","origin":"STT","maskMode":"NONE"}]}
            """;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @MockitoBean SttClient stt;
    @MockitoBean JudgmentClient judgments;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        String port = System.getenv("JG_MYSQL_IT_PORT");
        String user = System.getenv("JG_MYSQL_IT_USER");
        String password = System.getenv("JG_MYSQL_IT_PASSWORD");
        if (port == null || !port.matches("[1-9][0-9]{0,4}") || Integer.parseInt(port) > 65535
                || user == null || user.isBlank() || "root".equalsIgnoreCase(user.trim())
                || password == null || password.isBlank()) throw new IllegalStateException("Isolated DB required");
        IsolatedTestDatabase.pin(registry, "jdbc:mysql://127.0.0.1:" + port
                + "/jinsang_it?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"
                + "&connectTimeout=3000&socketTimeout=45000&rewriteBatchedStatements=true", user, password, "jinsang_it",
                "classpath:db/migration,classpath:db/mysql", "validate");
    }

    @Autowired com.jinsang.work.RecordJobLease recordLeases;
    @Autowired org.springframework.transaction.support.TransactionTemplate transactions;
    @Autowired RecordingService storedRecords;

    @Test
    void privateUploadReservesBeforePutAndRetriesRemovalAfterDelete() throws Exception {
        long id = storeForTest(login());
        long member = jdbc.queryForObject("SELECT owner_id FROM analysis_session WHERE id=?", Long.class, id);
        var client = org.mockito.Mockito.mock(software.amazon.awssdk.services.s3.S3Client.class);
        var objects = new PrivateAudioObjects(jdbc, "test-private", client);
        var service = new RecordingService(jdbc, recordLeases, objects, transactions);
        var payload = new RecordingUpload(UUID.randomUUID().toString(), java.time.Instant.now(), "audio/ogg",
                AUDIO, PrivateAudioObjects.hash(AUDIO));
        when(client.putObject(any(software.amazon.awssdk.services.s3.model.PutObjectRequest.class),
                any(software.amazon.awssdk.core.sync.RequestBody.class))).thenAnswer(call -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager
                    .isActualTransactionActive()).isFalse();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.store(member, payload))
                    .hasMessage("RECORD_BUSY");
            return software.amazon.awssdk.services.s3.model.PutObjectResponse.builder().build();
        });
        var receipt = service.store(member, payload);
        assertThat(receipt.created()).isTrue();
        assertThat(service.store(member, payload).created()).isFalse();
        var conflict = new RecordingUpload(payload.key(), payload.started(), payload.mime(), AUDIO, "different");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.store(member, conflict))
                .hasMessage("UPLOAD_CONFLICT");
        String key = jdbc.queryForObject("""
                SELECT o.object_key FROM private_audio_object o JOIN audio_asset a ON a.id=o.asset_id
                JOIN recorded_audio_blob b ON b.audio_asset_id=a.id WHERE a.session_id=?
                AND b.source_bytes IS NULL AND b.object_sha256=? AND o.reservation IS NULL
                """, String.class, receipt.recordId(), payload.fingerprint());
        objects.clean();
        storedRecords.delete(member, receipt.recordId(), false);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.store(member, payload))
                .hasMessage("UPLOAD_RETIRED");
        verify(client).putObject(any(software.amazon.awssdk.services.s3.model.PutObjectRequest.class),
                any(software.amazon.awssdk.core.sync.RequestBody.class));
        when(client.deleteObject(any(software.amazon.awssdk.services.s3.model.DeleteObjectRequest.class)))
                .thenThrow(new IllegalStateException())
                .thenReturn(software.amazon.awssdk.services.s3.model.DeleteObjectResponse.builder().build());
        objects.clean();
        assertThat(jdbc.update("UPDATE private_audio_object SET retry_at=UTC_TIMESTAMP(3) WHERE object_key=? AND attempts=1", key)).isOne();
        objects.clean();
        assertThat(jdbc.queryForList("SELECT 1 FROM private_audio_object WHERE object_key=?", key)).isEmpty();
    }

    @Autowired com.jinsang.work.RecordCapacity capacity;

    @Test
    void directRequestsRespectWorkerCapacityAndQueuedJobsRemainPending() throws Exception {
        var owner = login();
        long id = storeForTest(owner);
        String path = BASE + "/" + id;
        when(stt.transcribe(any(), any())).thenReturn(new SttTranscription("fixture", List.of(
                new SttUtterance(Speaker.A, "첫 발언", 0, 900, null),
                new SttUtterance(Speaker.B, "다음 발언", 950, 1500, null))));
        String job;
        var filler = new java.util.ArrayList<Long>();
        var other = login();
        long overflow = storeForTest(other);
        for (long member = -3; member < 0; member++) assertThat(capacity.acquire(member)).isTrue();
        try {
            for (String suffix : List.of("/stt", "/analyses")) {
                mvc.perform(post(path + suffix).session(owner).header(HEADER,"1")
                        .contentType("application/json").content("{\"versionNo\":1}"))
                        .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("RATE_LIMITED"));
            }
            var response = mvc.perform(post(path + "/jobs").session(owner).header(HEADER,"1")
                    .contentType("application/json").content("{\"phase\":\"STT\"}"))
                    .andExpect(status().isAccepted()).andReturn().getResponse();
            job = json.readTree(response.getContentAsString()).get("jobId").asText();
            org.awaitility.Awaitility.await().during(java.time.Duration.ofMillis(1500))
                    .atMost(5, TimeUnit.SECONDS).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT state FROM record_job WHERE job_id=?", String.class, job))
                            .isEqualTo("QUEUED"));
            for (int pair = 0; pair < 7; pair++) {
                var account = login();
                for (int index = 0; index < 2; index++) {
                    long record = storeForTest(account);
                    filler.add(record);
                    mvc.perform(post(BASE + "/" + record + "/jobs").session(account).header(HEADER, "1")
                            .contentType("application/json").content("{\"phase\":\"STT\"}"))
                            .andExpect(status().isAccepted());
                }
            }
            mvc.perform(post(BASE + "/" + overflow + "/jobs").session(other).header(HEADER, "1")
                    .contentType("application/json").content("{\"phase\":\"STT\"}"))
                    .andExpect(status().isServiceUnavailable());
            mvc.perform(get(BASE + "/jobs/active").session(other)).andExpect(jsonPath("$.length()").value(0));
            for (int visit = 0; visit < 2; visit++) {
                mvc.perform(get(BASE + "/jobs/active").session(owner)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].jobId").value(job))
                        .andExpect(jsonPath("$[0].state").value("QUEUED"));
            }
            org.mockito.Mockito.verifyNoInteractions(stt, judgments);
        } finally {
            for (long record : filler) jdbc.update("DELETE FROM record_job WHERE session_id=?", record);
            for (long member = -3; member < 0; member++) capacity.release(member);
        }
        org.awaitility.Awaitility.await().atMost(10, TimeUnit.SECONDS).untilAsserted(() ->
                mvc.perform(get(path + "/jobs/" + job).session(owner)).andExpect(jsonPath("$.status").value("DONE")));
        verify(stt).transcribe(any(), any());
    }

    private MockHttpSession login() throws Exception {
        String credentials = json.writeValueAsString(Map.of("email", UUID.randomUUID() + "@example.invalid",
                "password", "synthetic-" + UUID.randomUUID().toString().substring(0, 12) + "1"));
        mvc.perform(post("/api/v1/members").header(HEADER, "1").contentType("application/json")
                .content(credentials)).andExpect(status().isCreated());
        return (MockHttpSession) mvc.perform(post("/api/v1/sessions").header(HEADER, "1")
                .contentType("application/json").content(credentials)).andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }

    private MockHttpServletRequestBuilder upload(String key, String consent, byte[] bytes) {
        return multipart(BASE).file(new MockMultipartFile("audio", "ignored.ogg", "audio/ogg;codecs=opus", bytes))
                .param("recordedAt", "2026-01-01T01:02:03.000Z").param("sttConsent", consent)
                .header(HEADER, "1").header("Idempotency-Key", key).secure(true);
    }

    @Test
    void rejectsUnconfirmedInvalidCrossOriginAndAnonymousRequests() throws Exception {
        var owner = login();
        String key = UUID.randomUUID().toString();
        mvc.perform(upload(key, "true", AUDIO)).andExpect(status().isUnauthorized());
        mvc.perform(upload(key, "false", AUDIO).session(owner)).andExpect(status().isBadRequest());
        mvc.perform(upload(key, "true", AUDIO).param("sttConsent","true").session(owner))
                .andExpect(status().isBadRequest());
        mvc.perform(upload(key, "true", AUDIO).session(owner).header("Origin", "https://other.invalid"))
                .andExpect(status().isForbidden());
        mvc.perform(upload(key, "true", AUDIO).session(owner).header("X-Jinsang-Member", "0"))
                .andExpect(status().isUnauthorized());
        mvc.perform(upload(key, "true", new byte[20]).session(owner)).andExpect(status().isUnsupportedMediaType());
        mvc.perform(get(BASE).session(owner)).andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    void keepsTheOriginalWhenTranscriptionIsUnavailableAndAllowsAnOwnedRetry() throws Exception {
        var owner = login();
        byte[] mp4 = new byte[] {0, 0, 0, 16, 'f', 't', 'y', 'p', 'M', '4', 'A', ' ', 0, 0, 0, 0};
        var request = multipart(BASE).file(new MockMultipartFile("audio", "test.m4a", "audio/mp4", mp4))
                .param("recordedAt", "2026-01-01T01:02:03.000Z").param("sttConsent", "true")
                .header(HEADER, "1").header("Idempotency-Key", UUID.randomUUID().toString()).session(owner);
        var receipt = mvc.perform(request).andExpect(status().isCreated()).andReturn().getResponse();
        String path = BASE + "/" + json.readTree(receipt.getContentAsString()).get("recordId").asLong();
        when(stt.transcribe(eq(mp4), eq("audio/mp4")))
                .thenThrow(new SttException(SttException.ErrorCode.STT_NOT_CONFIGURED, "test"))
                .thenReturn(new SttTranscription("stub", List.of(
                        new SttUtterance(Speaker.A, "모의 응답", 0, 900, null))));
        mvc.perform(post(path + "/stt").session(owner).header(HEADER, "1"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("STT_NOT_CONFIGURED"));
        mvc.perform(get(path).session(owner)).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.hasAudio").value(true)).andExpect(jsonPath("$.result").isEmpty());
        mvc.perform(get(path + "/audio").session(owner)).andExpect(status().isOk()).andExpect(content().bytes(mp4));
        mvc.perform(post(path + "/stt").session(owner).header(HEADER, "1")).andExpect(status().isCreated());
        mvc.perform(get(path).session(owner)).andExpect(jsonPath("$.status").value("PENDING_REVIEW"));
        org.mockito.Mockito.verifyNoInteractions(judgments);
        mvc.perform(delete(path).session(owner).header(HEADER, "1")).andExpect(status().isNoContent());
        mvc.perform(get(path + "/audio").session(owner)).andExpect(status().isNotFound());
    }

    @Test
    void concurrentAnalysisReusesTheClaimAndProtectsAnInFlightRecord() throws Exception {
        var owner = login();
        var receipt = mvc.perform(upload(UUID.randomUUID().toString(), "true", AUDIO).session(owner))
                .andExpect(status().isCreated()).andReturn().getResponse();
        String path = BASE + "/" + json.readTree(receipt.getContentAsString()).get("recordId").asLong();
        when(stt.transcribe(any(), any())).thenReturn(new SttTranscription("stub", List.of(
                new SttUtterance(Speaker.A, "가상 문의", 0, 900, null),
                new SttUtterance(Speaker.B, "가상 안내", 950, 1500, null))));
        mvc.perform(post(path + "/stt").session(owner).header(HEADER, "1")).andExpect(status().isCreated());
        mvc.perform(put(path + "/transcript/review").session(owner).header(HEADER, "1")
                .contentType("application/json").content(REVIEW)).andExpect(status().isOk());
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(judgments.evaluate(any())).thenAnswer(call -> {
            entered.countDown();
            assertThat(release.await(15, TimeUnit.SECONDS)).isTrue();
            return new Judgment("NEEDS_INFO", null, null, null, null, null, "가상 사유", List.of("가상 질문"));
        });
        var worker = Executors.newSingleThreadExecutor();
        try {
            var first = worker.submit(() -> mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                            .contentType("application/json").content(analysisBody(1)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NEEDS_INFO")));
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                            .contentType("application/json").content(analysisBody(1)))
                    .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("PROCESSING"));
            for (String target : List.of(path, path + "/audio")) {
                mvc.perform(delete(target).session(owner).header(HEADER, "1"))
                        .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RECORD_BUSY"));
            }
            release.countDown();
            first.get(10, TimeUnit.SECONDS);
            verify(judgments).evaluate(any());
        } finally {
            release.countDown();
            worker.shutdownNow();
        }
        mvc.perform(delete(path).session(owner).header(HEADER, "1")).andExpect(status().isNoContent());
    }

    @Test
    void distinguishesInvalidEvidenceFromDeferredJudgmentAndKeepsAudio() throws Exception {
        var owner = login();
        String body = mvc.perform(upload(UUID.randomUUID().toString(), "true", AUDIO).session(owner))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long id = json.readTree(body).get("recordId").asLong();
        String path = BASE + "/" + id;
        when(stt.transcribe(any(), any())).thenReturn(new SttTranscription("stub", List.of(
                new SttUtterance(Speaker.A, "가상 발언", 0, 900, null),
                new SttUtterance(Speaker.B, "가상 안내", 950, 1500, null))));
        mvc.perform(post(path + "/stt").session(owner).header(HEADER, "1")).andExpect(status().isCreated());
        mvc.perform(put(path + "/transcript/review").session(owner).header(HEADER, "1")
                .contentType("application/json").content(REVIEW)).andExpect(status().isOk());
        when(judgments.evaluate(any())).thenReturn(
                new Judgment("READY", List.of(), "근거 없음", "가상", "가상", "가상", null, null),
                new Judgment("NEEDS_INFO", null, null, null, null, null, "앞부분 누락", List.of("어떤 절차였나요?")));
        mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                .contentType("application/json").content(analysisBody(1))).andExpect(status().isBadGateway());
        mvc.perform(get(path).session(owner)).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.result").isEmpty()).andExpect(jsonPath("$.hasAudio").value(true));
        mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                .contentType("application/json").content(analysisBody(1))).andExpect(status().isOk());
        mvc.perform(get(path).session(owner)).andExpect(jsonPath("$.status").value("NEEDS_INFO"))
                .andExpect(jsonPath("$.result").isEmpty()).andExpect(jsonPath("$.missing.reason").value("앞부분 누락"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM analysis_result WHERE session_id=?", Integer.class, id))
                .isEqualTo(1);
        mvc.perform(delete(path).session(owner).header(HEADER, "1")).andExpect(status().isNoContent());
    }

    @Test
    void savesOnceAndRestoresAnOwnersReviewedConversation() throws Exception {
        var owner = login();
        var other = login();
        String key = UUID.randomUUID().toString();
        String body = mvc.perform(upload(key, "true", AUDIO).session(owner)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("STORED")).andReturn().getResponse().getContentAsString();
        long id = json.readTree(body).get("recordId").asLong();
        String path = BASE + "/" + id;
        byte[] changed = AUDIO.clone();
        changed[changed.length - 1]++;
        mvc.perform(upload(key, "true", changed).session(owner)).andExpect(status().isConflict());
        mvc.perform(get(BASE).session(other)).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(get(path).session(other)).andExpect(status().isNotFound());
        mvc.perform(get(path + "/audio").session(other)).andExpect(status().isNotFound());
        mvc.perform(delete(path).session(other).header(HEADER, "1")).andExpect(status().isNotFound());
        mvc.perform(get(path + "/audio?download=true").header("Range", "bytes=0-3").session(owner))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control","no-store"))
                .andExpect(header().string("Accept-Ranges", "bytes"))
                .andExpect(content().bytes(AUDIO));
        mvc.perform(get(path + "/audio").header("Range","bytes=0-3").session(owner))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Accept-Ranges", "bytes"))
                .andExpect(header().string("Content-Range", "bytes 0-3/" + AUDIO.length))
                .andExpect(content().bytes("OggS".getBytes(StandardCharsets.US_ASCII)));
        mvc.perform(get(path + "/audio").header("Range", "bytes=5-12").session(owner))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Accept-Ranges", "bytes"))
                .andExpect(header().string("Content-Range", "bytes 5-12/" + AUDIO.length))
                .andExpect(content().bytes("OpusHead".getBytes(StandardCharsets.US_ASCII)));
        mvc.perform(get(path + "/audio").header("Range", "bytes=-3").session(owner))
                .andExpect(status().isPartialContent())
                .andExpect(content().bytes(java.util.Arrays.copyOfRange(AUDIO, AUDIO.length - 3, AUDIO.length)));
        mvc.perform(get(path + "/audio").header("Range", "bytes=9999-").session(owner))
                .andExpect(status().isRequestedRangeNotSatisfiable())
                .andExpect(header().string("Content-Range", "bytes */" + AUDIO.length));
        mvc.perform(get(BASE + "/not-a-number/audio")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        mvc.perform(get(BASE + "?before=not-a-number")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        mvc.perform(get(BASE + "/0/audio").session(owner)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_RECORD_ID"));
        mvc.perform(get(BASE + "/01/audio").session(owner)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_RECORD_ID"));
        mvc.perform(get(BASE + "/not-a-number/audio").session(owner)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_RECORD_ID"));
        mvc.perform(get(path + "/audio?download=maybe").session(owner)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        when(stt.transcribe(any(byte[].class), eq("audio/ogg"))).thenReturn(new SttTranscription("stub", List.of(
                new SttUtterance(Speaker.A, "가상 원문으로 접수했어요.", 0, 900, null),
                new SttUtterance(Speaker.B, "확인해 주세요.", 950, 1500, null))));
        mvc.perform(post(path + "/stt").header(HEADER, "1").session(owner)).andExpect(status().isCreated());
        mvc.perform(post(path + "/stt").header(HEADER, "1").session(owner)).andExpect(status().isOk());
        verify(stt).transcribe(eq(AUDIO), eq("audio/ogg"));
        verify(stt).deleteExternalTranscript("stub");
        mvc.perform(upload(key, "true", AUDIO).session(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.recordId").value(id)).andExpect(jsonPath("$.status").value("PENDING_REVIEW"));
        mvc.perform(get(path).session(owner)).andExpect(jsonPath("$.status").value("PENDING_REVIEW"))
                .andExpect(jsonPath("$.transcript").isEmpty());
        mvc.perform(delete(path + "/audio").session(owner).header(HEADER, "1")).andExpect(status().isConflict());
        mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                        .contentType("application/json").content(analysisBody(1)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REVIEW_REQUIRED"));
        org.mockito.Mockito.verifyNoInteractions(judgments);
        for (int i = 0; i < 2; i++) {
            mvc.perform(put(path + "/transcript/review").session(owner).header(HEADER, "1")
                    .contentType("application/json").content(REVIEW)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.maskState").value("REVIEWED"));
        }
        mvc.perform(put(path + "/transcript/review").session(owner).header(HEADER, "1")
                .contentType("application/json").content(REVIEW.replace("[가림]","후속 수정")))
                .andExpect(status().isConflict());
        mvc.perform(get(BASE).session(owner)).andExpect(jsonPath("$.items.length()").value(1));
        mvc.perform(get(BASE).param("status", "PENDING_REVIEW").session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1));
        mvc.perform(get(BASE).param("status", "COMPLETED").session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(get(BASE).param("status", "PENDING_REVIEW").param("verdict", "NEITHER").session(owner))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_FILTER"));
        when(judgments.evaluate(any())).thenAnswer(call -> {
            JudgmentClient.Conversation input = call.getArgument(0);
            assertThat(input.turns().get(0).text()).isEqualTo("[가림]으로 접수했어요.");
            assertThat(input.userRole()).isEqualTo("CUSTOMER");
            var findings = input.turns().stream().map(line -> new Judgment.Finding(line.role(), Judgment.Level.NONE,
                    null, List.of(line.id()), "통상적인 절차", null, null)).toList();
            return new Judgment("READY", findings, "접수 확인", "수고했어요.", "확인하기", "확인했어요.", null, null);
        });
        mvc.perform(post(path + "/analyses").session(other).header(HEADER, "1")
                .contentType("application/json").content(analysisBody(1))).andExpect(status().isNotFound());
        for (int i = 0; i < 2; i++) {
            mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                            .contentType("application/json").content(analysisBody(1)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        }
        verify(judgments).evaluate(any());
        mvc.perform(get(path).session(owner)).andExpect(jsonPath("$.result.verdict").value("NEITHER"))
                .andExpect(jsonPath("$.result.findings.length()").value(2))
                .andExpect(jsonPath("$.result.response.example").value("확인했어요."));
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM analysis_evidence e JOIN analysis_result r ON r.id=e.result_id
                WHERE r.session_id=?
                """, Integer.class, id)).isEqualTo(2);
        mvc.perform(delete(path + "/audio").session(owner).header(HEADER, "1")).andExpect(status().isNoContent());
        mvc.perform(get(path + "/audio").session(owner)).andExpect(status().isNotFound());
        mvc.perform(get(path).session(owner)).andExpect(jsonPath("$.hasAudio").value(false))
                .andExpect(jsonPath("$.result.summary").value("접수 확인"))
                .andExpect(jsonPath("$.transcript.turns[0].redactedText").value("[가림]으로 접수했어요."));
        mvc.perform(delete(path).session(owner).header(HEADER, "1")).andExpect(status().isNoContent());
        mvc.perform(get(path).session(owner)).andExpect(status().isNotFound());
        mvc.perform(upload(key, "true", AUDIO).session(owner)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("UPLOAD_RETIRED"));
        mvc.perform(get(BASE).session(owner)).andExpect(jsonPath("$.items.length()").value(0));
        verify(stt).transcribe(any(), any());
        mvc.perform(upload(key, "true", AUDIO).session(other)).andExpect(status().isCreated());
        mvc.perform(upload(UUID.randomUUID().toString(), "true", AUDIO).session(owner)).andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transcript_revision WHERE session_id=?", Integer.class, id))
                .isZero();
    }

    @Test
    void supplementsDeferredRecordUpToTwiceRetriesFailureWithoutConsumingAttemptAndStopsAtLimitReached()
            throws Exception {
        var owner = login();
        String uploadKey = UUID.randomUUID().toString();
        String body = mvc.perform(upload(uploadKey, "true", AUDIO).session(owner))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long id = json.readTree(body).get("recordId").asLong();
        String path = BASE + "/" + id;
        when(stt.transcribe(any(), any())).thenReturn(new SttTranscription("stub-sup", List.of(
                new SttUtterance(Speaker.A, "가상 발언 A", 0, 900, null),
                new SttUtterance(Speaker.B, "가상 발언 B", 950, 1500, null))));
        mvc.perform(post(path + "/stt").session(owner).header(HEADER, "1")).andExpect(status().isCreated());
        mvc.perform(put(path + "/transcript/review").session(owner).header(HEADER, "1")
                .contentType("application/json").content(REVIEW)).andExpect(status().isOk());

        when(judgments.evaluate(any()))
                .thenReturn(new Judgment("NEEDS_INFO", null, null, null, null, null, "1차 맥락 부족", List.of("질문 1")))
                .thenThrow(new RecordFailure(504, "ANALYSIS_TIMEOUT"))
                .thenReturn(new Judgment("NEEDS_INFO", null, null, null, null, null, "2차 맥락 부족", List.of("질문 2")))
                .thenReturn(new Judgment("NEEDS_INFO", null, null, null, null, null, "3차 맥락 부족", List.of("질문 3")));

        // 1차 분석 유보 -> 남은 보완 2회
        mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                        .contentType("application/json").content(analysisBody(1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NEEDS_INFO"));
        mvc.perform(get(path).session(owner))
                .andExpect(jsonPath("$.status").value("NEEDS_INFO"))
                .andExpect(jsonPath("$.supplementRemaining").value(2));

        String unchanged = REVIEW.replace("{\"employeeSpeaker\":", "{\"baseVersion\":1,\"employeeSpeaker\":")
                .replace("가상 상황", "  가상   상황  ").replace("확인해 주세요.", "확인해   주세요. ");
        mvc.perform(post(path + "/supplements").session(owner).header(HEADER, "1")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType("application/json").content(unchanged))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SUPPLEMENT_UNCHANGED"));
        mvc.perform(get(path).session(owner)).andExpect(jsonPath("$.supplementRemaining").value(2))
                .andExpect(jsonPath("$.transcript.version").value(1));

        // 1차 보완 (v2) 후 기술 실패(504) -> 같은 v2 재시도는 보완 횟수를 추가 소모하지 않음
        String sup1 = REVIEW.replace("{\"employeeSpeaker\":", "{\"baseVersion\":1,\"employeeSpeaker\":")
                .replace("가상 상황", "1차 보완 관찰 사실");
        String sup1Key = UUID.randomUUID().toString();
        mvc.perform(post(path + "/supplements").session(owner).header(HEADER, "1")
                        .header("Idempotency-Key", sup1Key).contentType("application/json").content(sup1))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.versionNo").value(2));
        // 뒤처진 v1 분석 요청은 외부 호출 없이 409 거절
        mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                        .contentType("application/json").content(analysisBody(1)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ANALYSIS_VERSION_MISMATCH"));
        verify(judgments, org.mockito.Mockito.times(1)).evaluate(any());
        mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                        .contentType("application/json").content(analysisBody(2)))
                .andExpect(status().isGatewayTimeout());
        mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                        .contentType("application/json").content(analysisBody(2)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NEEDS_INFO"));
        mvc.perform(get(path).session(owner))
                .andExpect(jsonPath("$.status").value("NEEDS_INFO"))
                .andExpect(jsonPath("$.supplementRemaining").value(1))
                .andExpect(jsonPath("$.missing.reason").value("2차 맥락 부족"));

        // v2 유보 후 지연된 v1 보완 요청(동일 키 재전송 vs 신규 키 지연 요청) 모두 v3를 소진하지 않음
        mvc.perform(post(path + "/supplements").session(owner).header(HEADER, "1")
                        .header("Idempotency-Key", sup1Key).contentType("application/json").content(sup1))
                .andExpect(status().isOk()).andExpect(jsonPath("$.versionNo").value(2));
        mvc.perform(post(path + "/supplements").session(owner).header(HEADER, "1")
                        .header("Idempotency-Key", sup1Key).contentType("application/json")
                        .content(sup1.replace("1차 보완 관찰 사실", "다른 내용")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SUPPLEMENT_CONFLICT"));
        mvc.perform(post(path + "/supplements").session(owner).header(HEADER, "1")
                        .header("Idempotency-Key", UUID.randomUUID().toString()).contentType("application/json")
                        .content(sup1))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SUPPLEMENT_VERSION_MISMATCH"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transcript_revision WHERE session_id=?", Integer.class, id))
                .isEqualTo(2);

        // 2차 보완 (baseVersion=2 -> v3) 후에도 유보 -> LIMIT_REACHED (상세는 NEEDS_INFO + supplementRemaining=0, NEITHER 대체 금지)
        String sup2 = REVIEW.replace("{\"employeeSpeaker\":", "{\"baseVersion\":2,\"employeeSpeaker\":")
                .replace("가상 상황", "2차 보완 관찰 사실");
        String sup2Key = UUID.randomUUID().toString();
        mvc.perform(post(path + "/supplements").session(owner).header(HEADER, "1")
                        .header("Idempotency-Key", sup2Key).contentType("application/json").content(sup2))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.versionNo").value(3));
        mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                        .contentType("application/json").content(analysisBody(2)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ANALYSIS_VERSION_MISMATCH"));
        mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                        .contentType("application/json").content(analysisBody(3)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("LIMIT_REACHED"));
        mvc.perform(get(path).session(owner))
                .andExpect(jsonPath("$.status").value("NEEDS_INFO"))
                .andExpect(jsonPath("$.supplementRemaining").value(0))
                .andExpect(jsonPath("$.result").isEmpty());

        mvc.perform(upload(uploadKey, "true", AUDIO).session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NEEDS_INFO"));

        // 3차 보완 차단 & 원본 보존 확인 후 정리
        mvc.perform(post(path + "/supplements").session(owner).header(HEADER, "1")
                        .header("Idempotency-Key", UUID.randomUUID().toString()).contentType("application/json")
                        .content(sup2.replace("\"baseVersion\":2,", "\"baseVersion\":3,")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SUPPLEMENT_LIMIT_REACHED"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM analysis_result WHERE session_id=?", Integer.class, id))
                .isEqualTo(3);
        mvc.perform(get(path + "/audio").session(owner)).andExpect(status().isOk()).andExpect(content().bytes(AUDIO));
        mvc.perform(delete(path).session(owner).header(HEADER, "1")).andExpect(status().isNoContent());
    }

    @Test
    void completesRecordAfterDeferralSupplementWithManualUtterance() throws Exception {
        var owner = login();
        String body = mvc.perform(upload(UUID.randomUUID().toString(), "true", AUDIO).session(owner))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long id = json.readTree(body).get("recordId").asLong();
        String path = BASE + "/" + id;
        when(stt.transcribe(any(), any())).thenReturn(new SttTranscription("stub-sup-done", List.of(
                new SttUtterance(Speaker.A, "초기 직원 발언", 0, 900, null),
                new SttUtterance(Speaker.B, "초기 고객 발언", 950, 1500, null))));
        mvc.perform(post(path + "/stt").session(owner).header(HEADER, "1")).andExpect(status().isCreated());
        mvc.perform(put(path + "/transcript/review").session(owner).header(HEADER, "1")
                .contentType("application/json").content(REVIEW)).andExpect(status().isOk());

        when(judgments.evaluate(any()))
                .thenReturn(new Judgment("NEEDS_INFO", null, null, null, null, null, "안내 여부 부족", List.of("안내했나요?")))
                .thenAnswer(call -> {
                    JudgmentClient.Conversation input = call.getArgument(0);
                    assertThat(input.version()).isEqualTo(2);
                    assertThat(input.turns()).hasSize(3);
                    assertThat(input.turns().get(1).origin()).isEqualTo("CORRECTED");
                    assertThat(input.turns().get(2).origin()).isEqualTo("MANUAL");
                    var findings = List.of(
                            new Judgment.Finding("EMPLOYEE", Judgment.Level.NONE, null,
                                    List.of(input.turns().get(0).id(), input.turns().get(2).id()),
                                    "절차를 안내했습니다.", null, null),
                            new Judgment.Finding("CUSTOMER", Judgment.Level.MILD, "반복 요구·운영 방해",
                                    List.of(input.turns().get(1).id()), "다소 성급한 표현", "응대 지연", "천천히 확인해 주세요."));
                    return new Judgment("READY", findings, "보완 후 정상 정리", "고생하셨어요.", "차분히 안내하세요.",
                            "영수증 확인 후 도와드릴게요.", null, null);
                });

        mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                        .contentType("application/json").content(analysisBody(1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NEEDS_INFO"));

        String supplementWithManual = """
                {"baseVersion":1,"employeeSpeaker":"A","userSpeaker":"A","contextRedacted":"환불 규정을 먼저 안내한 직후",
                 "turns":[
                   {"speaker":"A","redactedText":"[가림]으로 접수했어요.","origin":"CORRECTED","maskMode":"MANUAL"},
                   {"speaker":"B","redactedText":"확인해 주세요.","origin":"STT","maskMode":"NONE"},
                   {"speaker":"A","redactedText":"영수증 지참이 필요하다고 먼저 안내했습니다.","origin":"MANUAL","maskMode":"NONE"}
                 ]}
                """;
        mvc.perform(post(path + "/supplements").session(owner).header(HEADER, "1")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType("application/json").content(supplementWithManual))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.versionNo").value(2));
        // 뒤처진 화면의 v1 분석 요청은 외부 판정 호출 없이 409 거절, 최신 v2 요청만 정상 분석
        mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                        .contentType("application/json").content(analysisBody(1)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ANALYSIS_VERSION_MISMATCH"));
        verify(judgments, org.mockito.Mockito.times(1)).evaluate(any());
        mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                        .contentType("application/json").content(analysisBody(2)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        verify(judgments, org.mockito.Mockito.times(2)).evaluate(any());

        mvc.perform(get(path).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.supplementRemaining").value(0))
                .andExpect(jsonPath("$.missing").isEmpty())
                .andExpect(jsonPath("$.transcript.version").value(2))
                .andExpect(jsonPath("$.transcript.turns.length()").value(3))
                .andExpect(jsonPath("$.transcript.turns[2].origin").value("MANUAL"))
                .andExpect(jsonPath("$.result.verdict").value("NEITHER"))
                .andExpect(jsonPath("$.result.customerLevel").value("MILD"))
                .andExpect(jsonPath("$.result.findings.length()").value(2));

        // 완료 후 추가 보완 차단 (FR-024, FR-025)
        mvc.perform(post(path + "/supplements").session(owner).header(HEADER, "1")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType("application/json")
                        .content(supplementWithManual.replace("\"baseVersion\":1,", "\"baseVersion\":2,")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SUPPLEMENT_NOT_ALLOWED"));
        mvc.perform(delete(path).session(owner).header(HEADER, "1")).andExpect(status().isNoContent());
    }

    @Test
    void withdrawsOnlyTheConfirmedOwnerIncludingAnalysisChatAndOriginal() throws Exception {
        String password = "test-1-" + UUID.randomUUID().toString().substring(0, 12);
        String credentials = json.writeValueAsString(Map.of("email", UUID.randomUUID() + "@example.invalid",
                "password", password));
        mvc.perform(post("/api/v1/members").header(HEADER, "1").contentType("application/json")
                .content(credentials)).andExpect(status().isCreated());
        var signIn = mvc.perform(post("/api/v1/sessions").header(HEADER, "1").contentType("application/json")
                .content(credentials)).andExpect(status().isOk()).andReturn();
        long member = json.readTree(signIn.getResponse().getContentAsByteArray()).get("memberId").asLong();
        var owner = (MockHttpSession) signIn.getRequest().getSession(false);
        var old = (MockHttpSession) mvc.perform(post("/api/v1/sessions").header(HEADER, "1")
                .contentType("application/json").content(credentials)).andReturn().getRequest().getSession(false);
        var other = login();
        long id = storeForTest(owner);
        long otherId = storeForTest(other);
        String path = BASE + "/" + id;
        when(stt.transcribe(any(byte[].class), eq("audio/ogg"))).thenReturn(new SttTranscription("stub", List.of(
                new SttUtterance(Speaker.A, "예시 안내", 0, 100, null),
                new SttUtterance(Speaker.B, "예시 질문", 100, 200, null))));
        mvc.perform(post(path + "/stt").session(owner).header(HEADER, "1")).andExpect(status().isCreated());
        mvc.perform(put(path + "/transcript/review").session(owner).header(HEADER, "1")
                .contentType("application/json").content(REVIEW)).andExpect(status().isOk());
        when(judgments.evaluate(any())).thenAnswer(call -> {
            JudgmentClient.Conversation input = call.getArgument(0);
            var findings = input.turns().stream().map(line -> new Judgment.Finding(line.role(), Judgment.Level.NONE,
                    null, List.of(line.id()), "예시 근거", null, null)).toList();
            return new Judgment("READY", findings, "예시", "예시", "예시", "예시", null, null);
        });
        mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                .contentType("application/json").content(analysisBody(1))).andExpect(status().isOk());
        long result = jdbc.queryForObject("SELECT id FROM analysis_result WHERE session_id=?", Long.class, id);
        long asset = jdbc.queryForObject("SELECT id FROM audio_asset WHERE session_id=?", Long.class, id);
        jdbc.update("""
                INSERT INTO chat_message(result_id,seq_no,turn_key,role,content,status)
                VALUES (?,1,'sample','USER','예시','SUCCEEDED')
                """, result);
        mvc.perform(get(path + "/chat").session(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].content").value("예시"));
        mvc.perform(get(path + "/chat").session(other)).andExpect(status().isNotFound());
        mvc.perform(post(path + "/chat").session(other).header(HEADER, "1")
                .contentType("application/json").content("""
                        {"turnKey":"00000000-0000-4000-8000-000000000001","text":"예시","confirmed":true}
                        """)).andExpect(status().isNotFound());
        jdbc.update("INSERT INTO social_identity(member_id,provider,subject) VALUES (?,'google',?)",
                member, UUID.randomUUID().toString());
        jdbc.update("""
                INSERT INTO password_reset_token(user_id,token_hash,expires_at)
                VALUES (?,SHA2(UUID(),256),CURRENT_TIMESTAMP + INTERVAL 1 HOUR)
                """, member);
        mvc.perform(withdraw(other, member, password, "회원 탈퇴")).andExpect(status().isUnauthorized());
        mvc.perform(withdraw(owner, member, password, "")).andExpect(status().isBadRequest());
        mvc.perform(withdraw(owner, member, "wrong", "회원 탈퇴")).andExpect(status().isBadRequest());
        mvc.perform(withdraw(owner, member, password, "회원 탈퇴").header("Origin", "https://other.invalid"))
                .andExpect(status().isForbidden());
        long busy = storeForTest(owner);
        jdbc.update("UPDATE analysis_session SET status='TRANSCRIBING' WHERE id=?", busy);
        mvc.perform(withdraw(owner, member, password, "회원 탈퇴")).andExpect(status().isConflict());
        jdbc.update("UPDATE analysis_session SET status='STORED' WHERE id=?", busy);
        mvc.perform(get(path + "/audio").session(owner)).andExpect(content().bytes(AUDIO));
        mvc.perform(withdraw(owner, member, password, "회원 탈퇴")).andExpect(status().isNoContent());
        mvc.perform(get(path + "/audio").session(old)).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/" + otherId + "/audio").session(other)).andExpect(content().bytes(AUDIO));
        for (String target : List.of("app_user WHERE id", "social_identity WHERE member_id",
                "analysis_session WHERE owner_id", "password_reset_token WHERE user_id")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + target + "=?", Integer.class, member)).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM chat_message WHERE result_id=?",
                Integer.class, result)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM recorded_audio_blob WHERE audio_asset_id=?",
                Integer.class, asset)).isZero();
    }

    private long storeForTest(MockHttpSession owner) throws Exception {
        var response = mvc.perform(upload(UUID.randomUUID().toString(), "true", AUDIO).session(owner))
                .andExpect(status().isCreated()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).get("recordId").asLong();
    }

    private MockHttpServletRequestBuilder withdraw(MockHttpSession session, long member, String password,
                                                    String confirmation) throws Exception {
        return delete("/api/v1/members/me").session(session).header(HEADER, "1").contentType("application/json")
                .content(json.writeValueAsString(Map.of("memberId", member, "currentPassword", password,
                        "confirmation", confirmation)));
    }

    @Test
    void rejectsRemotePlaintextEvenWithForwardedScheme() throws Exception {
        for (String path : List.of(BASE, BASE + "/1/audio", "/api/v1/sessions/current")) {
            mvc.perform(get(path).header("X-Forwarded-Proto", "https").with(req -> {
                req.setRemoteAddr("192.0.2.1");
                return req;
            })).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HTTPS_REQUIRED"));
        }
    }

    private static String analysisBody(int versionNo) {
        return "{\"versionNo\":" + versionNo + "}";
    }

    @Test
    void defersWithoutProviderWhenOnlyManualSpeechRemainsForOneSpeaker() throws Exception {
        var owner = login();
        var receipt = mvc.perform(upload(UUID.randomUUID().toString(), "true", AUDIO).session(owner))
                .andExpect(status().isCreated()).andReturn().getResponse();
        String path = BASE + "/" + json.readTree(receipt.getContentAsString()).get("recordId").asLong();
        when(stt.transcribe(any(), any())).thenReturn(new SttTranscription("stub", List.of(
                new SttUtterance(Speaker.A, "가상 문의", 0, 900, null),
                new SttUtterance(Speaker.B, "가상 안내", 950, 1500, null))));
        mvc.perform(post(path + "/stt").session(owner).header(HEADER, "1")).andExpect(status().isCreated());
        mvc.perform(put(path + "/transcript/review").session(owner).header(HEADER, "1")
                .contentType("application/json").content(REVIEW.replace("STT", "MANUAL"))).andExpect(status().isOk());
        for (int i = 0; i < 2; i++) {
            mvc.perform(post(path + "/analyses").session(owner).header(HEADER, "1")
                            .contentType("application/json").content(analysisBody(1)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NEEDS_INFO"));
        }
        org.mockito.Mockito.verifyNoInteractions(judgments);
        mvc.perform(get(path).session(owner)).andExpect(jsonPath("$.missing.reason").isNotEmpty());
        mvc.perform(delete(path).session(owner).header(HEADER, "1")).andExpect(status().isNoContent());
    }

    @Test
    void streamsAcrossChunkBoundariesAndPreservesRangeOffsets() throws Exception {
        var owner = login();
        byte[] large = tone();
        var request = multipart(BASE).file(new MockMultipartFile("audio", "tone.wav", "audio/wav", large))
                .param("recordedAt", "2026-01-01T01:02:03.000Z").param("sttConsent", "true")
                .header(HEADER, "1").header("Idempotency-Key", UUID.randomUUID().toString()).secure(true);
        var receipt = mvc.perform(request.session(owner)).andExpect(status().isCreated()).andReturn().getResponse();
        String path = BASE + "/" + json.readTree(receipt.getContentAsString()).get("recordId").asLong();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        try {
            var download = pool.submit(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                mvc.perform(get(path + "/audio?download=true").session(owner)).andExpect(status().isOk())
                        .andExpect(content().bytes(large));
                return true;
            });
            var playback = pool.submit(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                mvc.perform(get(path + "/audio").session(owner).header("Range", "bytes=39-1048700"))
                        .andExpect(status().isPartialContent())
                        .andExpect(content().bytes(java.util.Arrays.copyOfRange(large, 39, 1048701)));
                return true;
            });
            download.get(60, java.util.concurrent.TimeUnit.SECONDS);
            playback.get(60, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        mvc.perform(delete(path).session(owner).header(HEADER, "1")).andExpect(status().isNoContent());
        mvc.perform(get(path + "/audio").session(owner)).andExpect(status().isNotFound());
    }

    @Test
    void recoversExpiredUploadAndStoresAllReviewedRowsInOrder() throws Exception {
        var owner = login();
        var key = UUID.randomUUID().toString();
        var receipt = mvc.perform(upload(key, "true", AUDIO).session(owner))
                .andExpect(status().isCreated()).andReturn().getResponse();
        long id = json.readTree(receipt.getContentAsString()).get("recordId").asLong();
        String path = BASE + "/" + id;
        jdbc.update("""
                UPDATE analysis_session SET status='TRANSCRIBING',job_token=UUID(),
                  job_deadline=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3)) WHERE id=?
                """, id);
        mvc.perform(upload(key, "true", AUDIO).session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));
        when(stt.transcribe(any(), any())).thenReturn(new SttTranscription("fixture", List.of(
                new SttUtterance(Speaker.A, "첫 발언", 0, 900, null),
                new SttUtterance(Speaker.B, "다음 발언", 950, 1500, null))));
        mvc.perform(post(path + "/stt").session(owner).header(HEADER, "1")).andExpect(status().isCreated());
        var body = json.readTree(REVIEW);
        var lines = (com.fasterxml.jackson.databind.node.ArrayNode) body.get("turns");
        for (int i = 2; i < 1200; i++) {
            lines.addObject().put("speaker", "A").put("redactedText", "발언 " + i)
                    .put("origin", "MANUAL").put("maskMode", "NONE");
        }
        mvc.perform(put(path + "/transcript/review").session(owner).header(HEADER, "1")
                .contentType("application/json").content(json.writeValueAsBytes(body)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.utterances.length()").value(1200))
                .andExpect(jsonPath("$.utterances[1199].redactedText").value("발언 1199"))
                .andExpect(jsonPath("$.utterances[1199].id").isNumber());
        mvc.perform(delete(path).session(owner).header(HEADER, "1")).andExpect(status().isNoContent());
    }

    @Test
    void distinguishesCaseInExternalIds() {
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()
                AND table_name='external_cleanup' AND collation_name='ascii_bin'
                """, Integer.class)).isEqualTo(5);
    }

    @Test
    void durableReceiptIsOwnedDeduplicatedAndReconciledWithoutResending() throws Exception {
        var owner = login();
        var other = login();
        long id = storeForTest(owner);
        String path = BASE + "/" + id + "/jobs";
        String key = UUID.randomUUID().toString();
        jdbc.update("""
                UPDATE analysis_session SET status='TRANSCRIBING',job_token=UUID(),
                  job_deadline=TIMESTAMPADD(MINUTE,2,CURRENT_TIMESTAMP(3)) WHERE id=?
                """, id);
        // Simulate a previous JVM leaving a running receipt.
        jdbc.update("""
                INSERT INTO record_job(job_id,session_id,requested_version,state,changed_at)
                VALUES (?,?,0,'RUNNING',CURRENT_TIMESTAMP(3)-INTERVAL 1 MINUTE)
                """, key, id);
        mvc.perform(post(path).session(owner).header(HEADER,"1").contentType("application/json")
                .content("{\"phase\":\"STT\"}")).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobId").value(key)).andExpect(jsonPath("$.status").value("PENDING"));
        mvc.perform(get(path + "/" + key).session(other)).andExpect(status().isNotFound());
        jdbc.update("UPDATE analysis_session SET job_deadline=CURRENT_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?", id);
        org.awaitility.Awaitility.await().atMost(15, TimeUnit.SECONDS).untilAsserted(() ->
                mvc.perform(get(path + "/" + key).session(owner)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.status").value("FAILED"))
                        .andExpect(jsonPath("$.code").value("STT_JOB_EXPIRED")));
        org.mockito.Mockito.verifyNoInteractions(stt);
        mvc.perform(delete(BASE + "/" + id).session(owner).header(HEADER,"1")).andExpect(status().isNoContent());
        assertThat(jdbc.queryForList("SELECT 1 FROM record_job WHERE job_id=?", key)).isEmpty();
    }

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("cleanupScheduler")
    org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler cleanupPool;

    @Test
    void acceptsAndFinishesSttWhileBothExternalCleanupThreadsAreBlocked() throws Exception {
        var owner = login();
        long id = storeForTest(owner);
        String path = BASE + "/" + id + "/jobs";
        when(stt.transcribe(any(), any())).thenReturn(new SttTranscription("fixture", List.of(
                new SttUtterance(Speaker.A, "첫 발언", 0, 900, null),
                new SttUtterance(Speaker.B, "다음 발언", 950, 1500, null))));
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        try {
            for (int i = 0; i < 2; i++) cleanupPool.execute(() -> {
                entered.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            });
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            var response = mvc.perform(post(path).session(owner).header(HEADER, "1")
                    .contentType("application/json").content("{\"phase\":\"STT\"}"))
                    .andExpect(status().isAccepted()).andReturn().getResponse();
            var key = json.readTree(response.getContentAsString()).get("jobId").asText();
            org.awaitility.Awaitility.await().atMost(10, TimeUnit.SECONDS).untilAsserted(() ->
                    mvc.perform(get(path + "/" + key).session(owner)).andExpect(status().isOk())
                            .andExpect(jsonPath("$.status").value("DONE")));
            verify(stt).transcribe(any(), any());
        } finally {
            release.countDown();
        }
    }

    private static byte[] tone() {
        // Exactly 25 MiB including the 44-byte header, 48 kHz mono PCM, about 273 seconds.
        var pcm = java.nio.ByteBuffer.allocate(25 * 1024 * 1024).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        pcm.putInt(0x46464952).putInt(pcm.capacity() - 8).putInt(0x45564157).putInt(0x20746d66).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(48000).putInt(96000)
                .putShort((short) 2).putShort((short) 16).putInt(0x61746164).putInt(pcm.capacity() - 44);
        while (pcm.hasRemaining()) pcm.putShort((short) (pcm.position() % 200 - 100));
        return pcm.array();
    }

    private static long p95(List<Long> samples) {
        return samples.stream().sorted().skip((samples.size() * 95L - 1) / 100).findFirst().orElseThrow() / 1000;
    }

    @Test
    void measuresThreeConcurrentTranscriptionsWithPlaybackAndDownloads() throws Exception {
        var large = tone();
        var sessions = List.of(login(), login(), login());
        var ids = new java.util.ArrayList<Long>();
        for (var owner : sessions) {
            var request = multipart(BASE).file(new MockMultipartFile("audio", "tone.wav", "audio/wav", large))
                    .param("recordedAt", "2026-01-01T01:02:03.000Z").param("sttConsent", "true")
                    .header(HEADER, "1").header("Idempotency-Key", UUID.randomUUID().toString()).secure(true);
            var response = mvc.perform(request.session(owner)).andExpect(status().isCreated()).andReturn().getResponse();
            ids.add(json.readTree(response.getContentAsString()).get("recordId").asLong());
        }
        var entered = new CountDownLatch(3);
        var release = new CountDownLatch(1);
        when(stt.transcribe(any(), any())).thenAnswer(call -> {
            byte[] bytes = call.getArgument(0);
            assertThat(java.util.Arrays.equals(bytes, large)).isTrue();
            entered.countDown();
            assertThat(release.await(60, TimeUnit.SECONDS)).isTrue();
            return new SttTranscription(UUID.randomUUID().toString(), List.of(
                    new SttUtterance(Speaker.A, "첫 발언", 0, 900, null),
                    new SttUtterance(Speaker.B, "다음 발언", 950, 1500, null)));
        });
        var memory = java.lang.management.ManagementFactory.getMemoryMXBean();
        long initial = memory.getHeapMemoryUsage().getUsed();
        var peak = new java.util.concurrent.atomic.AtomicLong(initial);
        var timer = Executors.newSingleThreadScheduledExecutor();
        var pool = Executors.newFixedThreadPool(6);
        var queries = new java.util.ArrayList<Long>();
        var ranges = new java.util.ArrayList<Long>();
        var downloads = new java.util.ArrayList<Long>();
        var work = new java.util.ArrayList<java.util.concurrent.Future<Long>>();
        try {
            timer.scheduleAtFixedRate(() -> peak.accumulateAndGet(memory.getHeapMemoryUsage().getUsed(), Math::max),
                    0, 20, TimeUnit.MILLISECONDS);
            for (int i = 0; i < 3; i++) {
                int index = i;
                work.add(pool.submit(() -> {
                    long start = System.nanoTime();
                    mvc.perform(post(BASE + "/" + ids.get(index) + "/stt").session(sessions.get(index))
                            .header(HEADER, "1")).andExpect(status().isCreated());
                    return (System.nanoTime() - start) / 1000000;
                }));
            }
            assertThat(entered.await(30, TimeUnit.SECONDS)).isTrue();
            var full = pool.submit(() -> {
                for (int i = 0; i < 3; i++) {
                    long start = System.nanoTime();
                    mvc.perform(get(BASE + "/" + ids.get(i) + "/audio?download=true").session(sessions.get(i)))
                            .andExpect(status().isOk()).andExpect(content().bytes(large));
                    downloads.add(System.nanoTime() - start);
                }
                return true;
            });
            var partial = pool.submit(() -> {
                for (int i = 0; i < 24; i++) {
                    int offset = i * 1048576 + 39;
                    long start = System.nanoTime();
                    mvc.perform(get(BASE + "/" + ids.get(i % 3) + "/audio").session(sessions.get(i % 3))
                            .header("Range", "bytes=" + offset + "-" + (offset + 1048575)))
                            .andExpect(status().isPartialContent())
                            .andExpect(content().bytes(java.util.Arrays.copyOfRange(large, offset, offset + 1048576)));
                    ranges.add(System.nanoTime() - start);
                }
                return true;
            });
            for (int i = 0; i < 100; i++) {
                long start = System.nanoTime();
                jdbc.queryForObject("SELECT status FROM analysis_session WHERE id=?", String.class, ids.get(i % 3));
                queries.add(System.nanoTime() - start);
                Thread.sleep(5);
            }
            full.get(40, TimeUnit.SECONDS);
            partial.get(10, TimeUnit.SECONDS);
            release.countDown();
            var durations = new java.util.ArrayList<Long>();
            for (var task : work) durations.add(task.get(20, TimeUnit.SECONDS));
            System.out.printf("LOAD_METRICS initialMiB=%d peakMiB=%d db100P95us=%d range24P95us=%d download3MaxUs=%d heldSttMs=%s%n",
                    initial >> 20, peak.get() >> 20, p95(queries), p95(ranges), p95(downloads), durations);
        } finally {
            release.countDown();
            timer.shutdownNow();
            pool.shutdownNow();
            for (int i = 0; i < 3; i++)
                mvc.perform(delete(BASE + "/" + ids.get(i)).session(sessions.get(i)).header(HEADER, "1"))
                        .andExpect(status().isNoContent());
        }
    }
}
