package com.jinsang.recording;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.analysis.Judgment;
import com.jinsang.analysis.JudgmentClient;
import com.jinsang.transcript.Speaker;
import com.jinsang.transcript.stt.SttClient;
import com.jinsang.transcript.stt.SttTranscription;
import com.jinsang.transcript.stt.SttUtterance;
import com.jinsang.work.RecordJobLease;
import com.jinsang.work.RecordJobLease.Phase;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Tests V8 and real InnoDB transactions on the existing disposable CI service, never real STT or LLM. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("mysql-it")
@EnabledIfEnvironmentVariable(named = "JG_MYSQL_IT_PORT", matches = "(?s).*")
class RecordJobLeaseMySqlTest {
    private static final String HEADER = "X-Jinsang-Request";
    private static final String BASE = "/api/v1/records";
    private static final byte[] AUDIO = "OggS\0OpusHead-disposable-lease-test".getBytes(StandardCharsets.US_ASCII);
    private static final String REVIEW = """
            {"employeeSpeaker":"A","userSpeaker":"B","contextRedacted":"가상 상황",
             "turns":[{"speaker":"A","redactedText":"[가림]으로 접수했어요.","origin":"CORRECTED","maskMode":"MANUAL"},
                      {"speaker":"B","redactedText":"확인해 주세요.","origin":"STT","maskMode":"NONE"}]}
            """;

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired RecordJobLease leases;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean SttClient stt;
    @MockitoBean JudgmentClient judgments;

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        RecordingMySqlTest.database(registry);
    }

    @Test
    void expiredTranscriptionAfterRestartCanBeRetriedOnceAndLegacyCompletionCannotReplaceIt() throws Exception {
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM flyway_schema_history WHERE version='8' AND success=TRUE
                """, Integer.class)).isEqualTo(1);
        Fixture record = upload();
        var previous = new TransactionTemplate(transactions).execute(
                status -> leases.start(record.ownerId(), record.id(), Phase.TRANSCRIPTION));
        assertThat(previous).isNotNull();
        assertThat(leases.canStartProvider(previous)).isTrue();

        mvc.perform(post(record.path() + "/stt").session(record.session()).header(HEADER, "1"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STT_IN_PROGRESS"));
        mvc.perform(delete(record.path()).session(record.session()).header(HEADER, "1"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RECORD_BUSY"));
        assertThat(token(record)).isEqualTo(previous.generation().toString());
        verifyNoInteractions(stt, judgments);

        expire(record, previous.generation().toString());
        mvc.perform(get(record.path()).session(record.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.hasAudio").value(true));
        mvc.perform(get(BASE).session(record.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].status").value("FAILED"))
                .andExpect(jsonPath("$.items[0].hasAudio").value(true));
        assertThat(token(record)).isEqualTo(previous.generation().toString()); // read-only GET
        when(stt.transcribe(eq(AUDIO), eq("audio/ogg"))).thenReturn(transcription());
        mvc.perform(post(record.path() + "/stt").session(record.session()).header(HEADER, "1"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.sessionStatus").value("PENDING_REVIEW"));
        mvc.perform(post(record.path() + "/stt").session(record.session()).header(HEADER, "1"))
                .andExpect(status().isOk());
        leases.fail(previous, "STT_JOB_EXPIRED");
        Boolean late = new TransactionTemplate(transactions).execute(
                status -> leases.publish(previous, "PENDING_REVIEW"));
        assertThat(late).isFalse();
        assertThat(token(record)).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transcript_revision WHERE session_id=?",
                Integer.class, record.id())).isEqualTo(1);
        mvc.perform(get(record.path() + "/audio").session(record.session()))
                .andExpect(status().isOk()).andExpect(content().bytes(AUDIO));
        verify(stt).transcribe(eq(AUDIO), eq("audio/ogg"));
    }

    @Test
    void expiredAnalysisCannotFinishOrSetFailureOverNewActiveLeaseAndOneFinalIsStored() throws Exception {
        Fixture record = upload();
        when(stt.transcribe(eq(AUDIO), eq("audio/ogg"))).thenReturn(transcription());
        mvc.perform(post(record.path() + "/stt").session(record.session()).header(HEADER, "1"))
                .andExpect(status().isCreated());
        mvc.perform(put(record.path() + "/transcript/review").session(record.session()).header(HEADER, "1")
                .contentType("application/json").content(REVIEW)).andExpect(status().isOk());

        var oldEntered = new CountDownLatch(1);
        var nextEntered = new CountDownLatch(1);
        var returnOld = new CountDownLatch(1);
        var returnNext = new CountDownLatch(1);
        var providerCalls = new AtomicInteger();
        when(judgments.evaluate(any())).thenAnswer(call -> {
            JudgmentClient.Conversation input = call.getArgument(0);
            if (providerCalls.incrementAndGet() == 1) {
                oldEntered.countDown();
                assertThat(returnOld.await(20, TimeUnit.SECONDS)).isTrue();
                return finalFrom(input, "만료된 이전 결과");
            }
            nextEntered.countDown();
            assertThat(returnNext.await(20, TimeUnit.SECONDS)).isTrue();
            return finalFrom(input, "새로 검증한 접수");
        });

        var pool = Executors.newFixedThreadPool(2);
        try {
            String v1 = "{\"versionNo\":1}";
            var old = pool.submit(() -> mvc.perform(post(record.path() + "/analyses")
                    .session(record.session()).header(HEADER, "1").contentType("application/json").content(v1))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ANALYSIS_JOB_EXPIRED")));
            assertThat(oldEntered.await(20, TimeUnit.SECONDS)).isTrue();
            String oldToken = token(record);
            assertThat(oldToken).isNotBlank();
            mvc.perform(post(record.path() + "/analyses").session(record.session()).header(HEADER, "1")
                            .contentType("application/json").content(v1))
                    .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("PROCESSING"));
            assertThat(token(record)).isEqualTo(oldToken);
            mvc.perform(delete(record.path()).session(record.session()).header(HEADER, "1"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RECORD_BUSY"));

            expire(record, oldToken);
            mvc.perform(get(record.path()).session(record.session())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.result").isEmpty());
            var next = pool.submit(() -> mvc.perform(post(record.path() + "/analyses")
                    .session(record.session()).header(HEADER, "1").contentType("application/json").content(v1))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED")));
            assertThat(nextEntered.await(20, TimeUnit.SECONDS)).isTrue();
            String nextToken = token(record);
            assertThat(nextToken).isNotBlank().isNotEqualTo(oldToken);
            returnOld.countDown();
            old.get(20, TimeUnit.SECONDS);
            assertThat(token(record)).isEqualTo(nextToken);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM analysis_result WHERE session_id=?",
                    Integer.class, record.id())).isZero();
            mvc.perform(get(record.path()).session(record.session())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("PROCESSING"));
            returnNext.countDown();
            next.get(20, TimeUnit.SECONDS);
        } finally {
            returnOld.countDown();
            returnNext.countDown();
            pool.shutdownNow();
        }

        assertThat(token(record)).isNull();
        mvc.perform(post(record.path() + "/analyses").session(record.session()).header(HEADER, "1")
                        .contentType("application/json").content("{\"versionNo\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        mvc.perform(get(record.path()).session(record.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.summary").value("새로 검증한 접수"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM analysis_result WHERE session_id=?",
                Integer.class, record.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM analysis_evidence e JOIN analysis_result r ON r.id=e.result_id
                 WHERE r.session_id=?
                """, Integer.class, record.id())).isEqualTo(2);
        verify(judgments, times(2)).evaluate(any());
    }

    @Test
    void expiredTranscriptionCanBeDeletedWithoutResendingOrKeepingPrivateBlob() throws Exception {
        Fixture record = upload();
        Long asset = jdbc.queryForObject("SELECT id FROM audio_asset WHERE session_id=?", Long.class, record.id());
        var lease = new TransactionTemplate(transactions).execute(
                status -> leases.start(record.ownerId(), record.id(), Phase.TRANSCRIPTION));
        assertThat(lease).isNotNull();
        mvc.perform(delete(record.path()).session(record.session()).header(HEADER, "1"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RECORD_BUSY"));
        expire(record, lease.generation().toString());
        mvc.perform(delete(record.path()).session(record.session()).header(HEADER, "1"))
                .andExpect(status().isNoContent());
        mvc.perform(get(record.path()).session(record.session())).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM recorded_audio_blob WHERE audio_asset_id=?",
                Integer.class, asset)).isZero();
        verifyNoInteractions(stt, judgments);
    }

    private Fixture upload() throws Exception {
        String email = UUID.randomUUID() + "@example.invalid";
        String credentials = json.writeValueAsString(Map.of(
                "email", email, "password", "synthetic-" + UUID.randomUUID().toString().substring(0, 12) + "1"));
        mvc.perform(post("/api/v1/members").header(HEADER, "1").contentType("application/json")
                .content(credentials)).andExpect(status().isCreated());
        MockHttpSession session = (MockHttpSession) mvc.perform(post("/api/v1/sessions").header(HEADER, "1")
                .contentType("application/json").content(credentials)).andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
        long owner = jdbc.queryForObject("SELECT id FROM app_user WHERE email=?", Long.class, email);
        String body = mvc.perform(multipart(BASE).file(new MockMultipartFile("audio", "test.ogg", "audio/ogg", AUDIO))
                .param("recordedAt", "2026-01-01T01:02:03.000Z").param("sttConsent", "true")
                .header(HEADER, "1").header("Idempotency-Key", UUID.randomUUID().toString())
                .session(session).secure(true)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return new Fixture(owner, json.readTree(body).get("recordId").asLong(), session);
    }

    private void expire(Fixture record, String generation) {
        assertThat(jdbc.update("""
                UPDATE analysis_session SET job_deadline=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3))
                 WHERE id=? AND owner_id=? AND job_token=?
                """, record.id(), record.ownerId(), generation)).isEqualTo(1);
    }

    private String token(Fixture record) {
        return jdbc.queryForObject("SELECT job_token FROM analysis_session WHERE id=? AND owner_id=?",
                String.class, record.id(), record.ownerId());
    }

    private static SttTranscription transcription() {
        return new SttTranscription("mock-only", List.of(
                new SttUtterance(Speaker.A, "가상 안내", 0, 900, null),
                new SttUtterance(Speaker.B, "가상 문의", 950, 1500, null)));
    }

    private static Judgment finalFrom(JudgmentClient.Conversation input, String summary) {
        var findings = input.turns().stream().map(line -> new Judgment.Finding(line.role(), Judgment.Level.NONE,
                null, List.of(line.id()), "통상적인 절차", null, null)).toList();
        return new Judgment("READY", findings, summary, "수고했어요.", "확인하기", "확인했어요.", null, null);
    }

    private record Fixture(long ownerId, long id, MockHttpSession session) {
        String path() { return BASE + "/" + id; }
    }
}
