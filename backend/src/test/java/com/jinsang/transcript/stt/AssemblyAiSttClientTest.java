package com.jinsang.transcript.stt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.jinsang.transcript.Speaker;
import com.jinsang.transcript.stt.SttException.ErrorCode;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class AssemblyAiSttClientTest {
    private static final String BASE_URL = "https://api.assemblyai.test";
    private static final String TEST_API_KEY = "synthetic-test-key";

    private JdbcTemplate jdbc;
    private RestClient http;
    private AssemblyAiProperties properties;
    private RestClient.Builder builder;
    private MockRestServiceServer server;
    private AssemblyAiSttClient client;

    @BeforeEach
    void setUp() {
        properties = new AssemblyAiProperties();
        properties.setApiKey(TEST_API_KEY);
        properties.setBaseUrl(BASE_URL);
        properties.setSpeechModels(List.of("assemblyai-stt-3-7"));
        properties.setLanguageCode("ko");
        properties.setPollIntervalMs(0);
        properties.setMaxPollAttempts(3);
        properties.setDeleteRetryCount(1);

        builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("db/mysql/V11__external_cleanup.sql")).execute(db);
        jdbc = new JdbcTemplate(db);
        http = builder.build();
        client = new AssemblyAiSttClient(http, properties, millis -> {}, new ExternalCleanup(jdbc, http, properties));
    }

    @Test
    void uploadsPollsParsesUtterancesAndDeletesExternalTranscript() {
        byte[] syntheticAudio = new byte[] {1, 2, 3, 4};

        server.expect(requestTo(BASE_URL + "/v2/upload"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, TEST_API_KEY))
                .andExpect(content().contentType(MediaType.APPLICATION_OCTET_STREAM))
                .andExpect(content().bytes(syntheticAudio))
                .andRespond(withSuccess("{\"upload_url\":\"https://cdn.assemblyai.test/upload-1\"}",
                        MediaType.APPLICATION_JSON));

        server.expect(requestTo(BASE_URL + "/v2/transcript"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, TEST_API_KEY))
                .andExpect(jsonPath("$.audio_url").value("https://cdn.assemblyai.test/upload-1"))
                .andExpect(jsonPath("$.speech_models[0]").value("assemblyai-stt-3-7"))
                .andExpect(jsonPath("$.language_code").value("ko"))
                .andExpect(jsonPath("$.speaker_labels").value(true))
                .andExpect(jsonPath("$.format_text").value(true))
                .andRespond(withSuccess("{\"id\":\"tx-100\",\"status\":\"queued\"}", MediaType.APPLICATION_JSON));

        server.expect(requestTo(BASE_URL + "/v2/transcript/tx-100"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, TEST_API_KEY))
                .andRespond(withSuccess("{\"id\":\"tx-100\",\"status\":\"processing\"}", MediaType.APPLICATION_JSON));

        server.expect(requestTo(BASE_URL + "/v2/transcript/tx-100"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, TEST_API_KEY))
                .andRespond(withSuccess("""
                        {
                          "id": "tx-100",
                          "status": "completed",
                          "utterances": [
                            {"speaker": "A", "text": "가상 발언 하나입니다.", "start": 100, "end": 1200, "confidence": 0.9512},
                            {"speaker": "B", "text": "가상 응답 둘입니다.", "start": 1300, "end": 2500, "confidence": 0.884}
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        server.expect(requestTo(BASE_URL + "/v2/transcript/tx-100"))
                .andExpect(method(HttpMethod.DELETE))
                .andExpect(header(HttpHeaders.AUTHORIZATION, TEST_API_KEY))
                .andRespond(withSuccess("{\"id\":\"tx-100\"}", MediaType.APPLICATION_JSON));

        SttTranscription result = client.transcribe(syntheticAudio, "audio/webm");
        client.deleteExternalTranscript(result.externalTranscriptId());
        assertThat(pending()).isZero();

        server.verify();
        assertThat(result.externalTranscriptId()).isEqualTo("tx-100");
        assertThat(result.utterances()).hasSize(2);
        assertThat(result.utterances().get(0)).isEqualTo(
                new SttUtterance(Speaker.A, "가상 발언 하나입니다.", 100, 1200, new BigDecimal("0.9512")));
        assertThat(result.utterances().get(1)).isEqualTo(
                new SttUtterance(Speaker.B, "가상 응답 둘입니다.", 1300, 2500, new BigDecimal("0.8840")));
    }

    @Test
    void rejectsWithoutExternalCallsWhenApiKeyIsMissing() {
        properties.setApiKey("");

        assertThatThrownBy(() -> client.transcribe(new byte[] {1, 2}, "audio/webm"))
                .isInstanceOf(SttException.class)
                .extracting(ex -> ((SttException) ex).errorCode())
                .isEqualTo(ErrorCode.STT_NOT_CONFIGURED);
        server.verify();
    }

    @Test
    void deletesExternalTranscriptAndFailsWhenUtterancesAreEmpty() {
        server.expect(requestTo(BASE_URL + "/v2/upload"))
                .andRespond(withSuccess("{\"upload_url\":\"https://cdn.assemblyai.test/upload-2\"}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript"))
                .andRespond(withSuccess("{\"id\":\"tx-empty\",\"status\":\"queued\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript/tx-empty"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":\"tx-empty\",\"status\":\"completed\",\"utterances\":[]}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript/tx-empty"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.transcribe(new byte[] {1, 2}, "audio/webm"))
                .isInstanceOf(SttException.class)
                .extracting(ex -> ((SttException) ex).errorCode())
                .isEqualTo(ErrorCode.STT_EMPTY_TRANSCRIPT);
        server.verify();
    }

    @Test
    void cleansUpAndThrowsUpstreamErrorWhenAssemblyAiReturnsErrorStatus() {
        server.expect(requestTo(BASE_URL + "/v2/upload"))
                .andRespond(withSuccess("{\"upload_url\":\"https://cdn.assemblyai.test/upload-3\"}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript"))
                .andRespond(withSuccess("{\"id\":\"tx-err\",\"status\":\"queued\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript/tx-err"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":\"tx-err\",\"status\":\"error\",\"error\":\"decode failed\"}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript/tx-err"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.transcribe(new byte[] {1, 2}, "audio/webm"))
                .isInstanceOf(SttException.class)
                .extracting(ex -> ((SttException) ex).errorCode())
                .isEqualTo(ErrorCode.STT_UPSTREAM_FAILED);
        server.verify();
    }

    @Test
    void cleansUpAndThrowsTimeoutWhenMaxPollAttemptsAreExceeded() {
        properties.setMaxPollAttempts(2);
        server.expect(requestTo(BASE_URL + "/v2/upload"))
                .andRespond(withSuccess("{\"upload_url\":\"https://cdn.assemblyai.test/upload-4\"}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript"))
                .andRespond(withSuccess("{\"id\":\"tx-slow\",\"status\":\"queued\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript/tx-slow"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":\"tx-slow\",\"status\":\"processing\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript/tx-slow"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":\"tx-slow\",\"status\":\"processing\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript/tx-slow"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.transcribe(new byte[] {1, 2}, "audio/webm"))
                .isInstanceOf(SttException.class)
                .extracting(ex -> ((SttException) ex).errorCode())
                .isEqualTo(ErrorCode.STT_TIMEOUT);
        server.verify();
    }

    @Test
    void cleansUpExternalTranscriptWhenPollingFailsWithHttpError() {
        server.expect(requestTo(BASE_URL + "/v2/upload"))
                .andRespond(withSuccess("{\"upload_url\":\"https://cdn.assemblyai.test/upload-5\"}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript"))
                .andRespond(withSuccess("{\"id\":\"tx-poll-err\",\"status\":\"queued\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript/tx-poll-err"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withServerError());
        server.expect(requestTo(BASE_URL + "/v2/transcript/tx-poll-err"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.transcribe(new byte[] {1, 2}, "audio/webm"))
                .isInstanceOf(SttException.class)
                .extracting(ex -> ((SttException) ex).errorCode())
                .isEqualTo(ErrorCode.STT_UPSTREAM_FAILED);
        server.verify();
    }

    @Test
    void retriesDeleteAndNeverPropagatesFailureSoSavedTranscriptRemainsIntact() {
        server.expect(requestTo(BASE_URL + "/v2/transcript/tx-del"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withServerError());
        server.expect(requestTo(BASE_URL + "/v2/transcript/tx-del"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withServerError());

        assertThatCode(() -> client.deleteExternalTranscript("tx-del"))
                .doesNotThrowAnyException();
        server.verify();
    }

    private int pending() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM external_cleanup", Integer.class);
    }

    private void restart() {
        jdbc.update("UPDATE external_cleanup SET due_ms=0 WHERE due_ms IS NOT NULL");
        new ExternalCleanup(jdbc, http, properties).recover();
    }

    @Test
    void recoversExactUploadFromSecondPageWithoutFollowingLinks() {
        server.expect(requestTo(BASE_URL + "/v2/upload"))
                .andRespond(withSuccess("{\"upload_url\":\"https://cdn.test/private\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript")).andRespond(withServerError());
        server.expect(requestTo(BASE_URL + "/v2/transcript?limit=100")).andRespond(withSuccess("""
                {"page_details":{"prev_url":"https://other.invalid/"},
                 "transcripts":[{"id":"other","audio_url":"https://cdn.test/private2"}]}
                """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript?limit=100&before_id=other")).andRespond(withSuccess("""
                {"transcripts":[{"id":"match","audio_url":"https://cdn.test/private"}]}
                """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript/match")).andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess());
        assertThatThrownBy(() -> client.transcribe(new byte[]{1}, "audio/webm")).isInstanceOf(SttException.class);
        assertThat(jdbc.queryForMap("SELECT * FROM external_cleanup").toString()).doesNotContain("private", TEST_API_KEY);
        restart();
        assertThat(pending()).isOne();
        restart();
        assertThat(pending()).isZero();
        server.verify();
    }

    @Test
    void retainsUnknownUploadForReviewWithoutGuessing() {
        server.expect(requestTo(BASE_URL + "/v2/upload")).andRespond(withServerError());
        assertThatThrownBy(() -> client.transcribe(new byte[]{1}, "audio/webm")).isInstanceOf(SttException.class);
        restart();
        restart();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM external_cleanup WHERE due_ms IS NULL", Integer.class))
                .isOne();
        server.verify();
    }

    @Test
    void retriesAcrossRestartsAndOnlyAcknowledgesCompletedDeletion() {
        server.expect(requestTo(BASE_URL + "/v2/upload"))
                .andRespond(withSuccess("{\"upload_url\":\"https://cdn.test/a\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v2/transcript"))
                .andRespond(withSuccess("{\"id\":\"known\"}", MediaType.APPLICATION_JSON));
        String url = BASE_URL + "/v2/transcript/known";
        server.expect(requestTo(url)).andExpect(method(HttpMethod.GET)).andRespond(withServerError());
        for (int i = 0; i < 3; i++) {
            server.expect(requestTo(url)).andExpect(method(HttpMethod.DELETE)).andRespond(withServerError());
        }
        server.expect(requestTo(url)).andExpect(method(HttpMethod.DELETE)).andRespond(withSuccess());
        assertThatThrownBy(() -> client.transcribe(new byte[]{1}, "audio/webm")).isInstanceOf(SttException.class);
        assertThat(pending()).isOne();
        restart();
        assertThat(pending()).isOne();
        new ExternalCleanup(jdbc, http, properties).recover();
        assertThat(pending()).isOne();
        restart();
        assertThat(pending()).isZero();
        server.verify();
    }

    @Test
    void missingRemoteObjectCompletesOnlyTheMatchingJob() {
        var queue = new ExternalCleanup(jdbc, http, properties);
        queue.identified(queue.begin(), "gone");
        server.expect(requestTo(BASE_URL + "/v2/transcript/gone")).andExpect(method(HttpMethod.DELETE))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                        .withStatus(org.springframework.http.HttpStatus.NOT_FOUND));
        queue.deleteNow("gone");
        assertThat(pending()).isZero();
        server.verify();
    }

    @Test
    void failedIdWriteStillDeletesByJobKey() {
        var queue = new ExternalCleanup(jdbc, http, properties);
        String key = queue.begin();
        queue.begin();
        jdbc.execute("ALTER TABLE external_cleanup ADD CONSTRAINT simulate_failure CHECK (transcript_id IS NULL)");
        server.expect(requestTo(BASE_URL + "/v2/transcript/known")).andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess());
        assertThatThrownBy(() -> queue.trackOrDelete(key, "known"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(pending()).isOne();
        assertThat(jdbc.queryForObject("SELECT job_id FROM external_cleanup", String.class)).isNotEqualTo(key);
        server.verify();
    }

    @Test
    void stopsRepeatedEmptyScansAndPreservesTheJobForReview() {
        var queue = new ExternalCleanup(jdbc, http, properties);
        queue.uploaded(queue.begin(), "synthetic");
        for (int i = 0; i < 3; i++) {
            server.expect(requestTo(BASE_URL + "/v2/transcript?limit=100"))
                    .andRespond(withSuccess("{\"transcripts\":[]}", MediaType.APPLICATION_JSON));
        }
        for (int i = 0; i < 5; i++) restart();
        assertThat(jdbc.queryForObject("SELECT attempts FROM external_cleanup WHERE due_ms IS NULL", Integer.class))
                .isEqualTo(3);
        server.verify();
    }
}
