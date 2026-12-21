package com.jinsang.transcript.stt;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.jinsang.transcript.Speaker;
import com.jinsang.transcript.stt.SttException.ErrorCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

public class AssemblyAiSttClient implements SttClient {
    private static final Logger log = LoggerFactory.getLogger(AssemblyAiSttClient.class);

    private final RestClient restClient;
    private final AssemblyAiProperties properties;
    private final Sleeper sleeper;

    public AssemblyAiSttClient(RestClient restClient, AssemblyAiProperties properties) {
        this(restClient, properties, Thread::sleep);
    }

    AssemblyAiSttClient(RestClient restClient, AssemblyAiProperties properties, Sleeper sleeper) {
        this.restClient = Objects.requireNonNull(restClient, "restClient");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    @Override
    public SttTranscription transcribe(byte[] audioBytes, String contentType) {
        if (!properties.isConfigured()) {
            throw new SttException(ErrorCode.STT_NOT_CONFIGURED, "AssemblyAI API key is not configured");
        }
        if (audioBytes == null || audioBytes.length == 0) {
            throw new SttException(ErrorCode.STT_INVALID_AUDIO, "Audio payload must not be empty");
        }

        String uploadUrl = uploadAudio(audioBytes);
        String transcriptId = createTranscript(uploadUrl);
        try {
            TranscriptResponse completed = pollUntilCompleted(transcriptId);
            List<SttUtterance> utterances = parseUtterances(completed);
            if (utterances.isEmpty()) {
                throw new SttException(ErrorCode.STT_EMPTY_TRANSCRIPT, "STT returned no usable utterances");
            }
            return new SttTranscription(transcriptId, utterances);
        } catch (RuntimeException ex) {
            deleteExternalTranscript(transcriptId);
            throw ex;
        }
    }

    @Override
    public void deleteExternalTranscript(String externalTranscriptId) {
        if (!properties.isConfigured() || externalTranscriptId == null || externalTranscriptId.isBlank()) {
            return;
        }
        int totalAttempts = 1 + properties.getDeleteRetryCount();
        Exception lastFailure = null;
        for (int attempt = 1; attempt <= totalAttempts; attempt++) {
            try {
                restClient.delete()
                        .uri(properties.getBaseUrl() + "/v2/transcript/{id}", externalTranscriptId)
                        .header(HttpHeaders.AUTHORIZATION, properties.getApiKey())
                        .retrieve()
                        .toBodilessEntity();
                return;
            } catch (RestClientException ex) {
                lastFailure = ex;
            }
        }
        log.warn("Failed to delete external AssemblyAI transcript id={} after {} attempts: {}",
                externalTranscriptId, totalAttempts,
                lastFailure == null ? "unknown" : lastFailure.getClass().getSimpleName());
    }

    private String uploadAudio(byte[] audioBytes) {
        try {
            UploadResponse response = restClient.post()
                    .uri(properties.getBaseUrl() + "/v2/upload")
                    .header(HttpHeaders.AUTHORIZATION, properties.getApiKey())
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .body(audioBytes)
                    .retrieve()
                    .body(UploadResponse.class);
            if (response == null || response.uploadUrl() == null || response.uploadUrl().isBlank()) {
                throw new SttException(ErrorCode.STT_UPSTREAM_FAILED, "AssemblyAI upload returned empty upload_url");
            }
            return response.uploadUrl();
        } catch (SttException ex) {
            throw ex;
        } catch (RestClientException ex) {
            throw new SttException(ErrorCode.STT_UPSTREAM_FAILED, "AssemblyAI audio upload failed", ex);
        }
    }

    private String createTranscript(String uploadUrl) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("audio_url", uploadUrl);
        body.put("speech_models", properties.getSpeechModels());
        body.put("language_code", properties.getLanguageCode());
        body.put("speaker_labels", true);
        body.put("format_text", true);

        try {
            TranscriptResponse response = restClient.post()
                    .uri(properties.getBaseUrl() + "/v2/transcript")
                    .header(HttpHeaders.AUTHORIZATION, properties.getApiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(TranscriptResponse.class);
            if (response == null || response.id() == null || response.id().isBlank()) {
                throw new SttException(ErrorCode.STT_UPSTREAM_FAILED, "AssemblyAI transcript creation returned empty id");
            }
            return response.id();
        } catch (SttException ex) {
            throw ex;
        } catch (RestClientException ex) {
            throw new SttException(ErrorCode.STT_UPSTREAM_FAILED, "AssemblyAI transcript creation failed", ex);
        }
    }

    private TranscriptResponse pollUntilCompleted(String transcriptId) {
        for (int attempt = 1; attempt <= properties.getMaxPollAttempts(); attempt++) {
            TranscriptResponse response = fetchTranscript(transcriptId);
            String status = response.status() == null ? "" : response.status().trim().toLowerCase();
            if ("completed".equals(status)) {
                return response;
            }
            if ("error".equals(status)) {
                throw new SttException(ErrorCode.STT_UPSTREAM_FAILED, "AssemblyAI transcript failed");
            }
            if (attempt < properties.getMaxPollAttempts() && properties.getPollIntervalMs() > 0) {
                try {
                    sleeper.sleep(properties.getPollIntervalMs());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new SttException(ErrorCode.STT_TIMEOUT, "Interrupted while polling AssemblyAI", ex);
                }
            }
        }
        throw new SttException(ErrorCode.STT_TIMEOUT, "AssemblyAI polling timed out");
    }

    private TranscriptResponse fetchTranscript(String transcriptId) {
        try {
            TranscriptResponse response = restClient.get()
                    .uri(properties.getBaseUrl() + "/v2/transcript/{id}", transcriptId)
                    .header(HttpHeaders.AUTHORIZATION, properties.getApiKey())
                    .retrieve()
                    .body(TranscriptResponse.class);
            if (response == null) {
                throw new SttException(ErrorCode.STT_UPSTREAM_FAILED, "AssemblyAI poll returned empty body");
            }
            return response;
        } catch (SttException ex) {
            throw ex;
        } catch (RestClientException ex) {
            throw new SttException(ErrorCode.STT_UPSTREAM_FAILED, "AssemblyAI poll failed", ex);
        }
    }

    private List<SttUtterance> parseUtterances(TranscriptResponse response) {
        if (response.utterances() == null || response.utterances().isEmpty()) {
            return List.of();
        }
        List<SttUtterance> result = new ArrayList<>();
        for (UtteranceItem item : response.utterances()) {
            if (item == null || item.text() == null || item.text().isBlank()) {
                continue;
            }
            Integer startMs = sanitizeStartMs(item.start());
            Integer endMs = sanitizeEndMs(startMs, item.end());
            if (startMs != null && endMs == null) {
                startMs = null;
            }
            BigDecimal confidence = sanitizeConfidence(item.confidence());
            result.add(new SttUtterance(
                    Speaker.fromExternalLabel(item.speaker()),
                    item.text().trim(),
                    startMs,
                    endMs,
                    confidence));
        }
        return List.copyOf(result);
    }

    private static Integer sanitizeStartMs(Integer rawStart) {
        if (rawStart == null || rawStart < 0) {
            return null;
        }
        return rawStart;
    }

    private static Integer sanitizeEndMs(Integer startMs, Integer rawEnd) {
        if (startMs == null || rawEnd == null || rawEnd < startMs) {
            return null;
        }
        return rawEnd;
    }

    private static BigDecimal sanitizeConfidence(Double raw) {
        if (raw == null || raw.isNaN() || raw.isInfinite() || raw < 0.0 || raw > 1.0) {
            return null;
        }
        return BigDecimal.valueOf(raw).setScale(4, RoundingMode.HALF_UP);
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record UploadResponse(@JsonProperty("upload_url") String uploadUrl) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record TranscriptResponse(
            String id,
            String status,
            String error,
            List<UtteranceItem> utterances
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record UtteranceItem(
            String speaker,
            String text,
            Integer start,
            Integer end,
            Double confidence
    ) {}
}
