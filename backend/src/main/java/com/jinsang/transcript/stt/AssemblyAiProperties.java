package com.jinsang.transcript.stt;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "jg.stt.assemblyai")
public class AssemblyAiProperties {
    private String apiKey = "";
    private String baseUrl = "https://api.assemblyai.com";
    private List<String> speechModels = List.of("assemblyai-stt-3-7");
    private String languageCode = "ko";
    private int connectTimeoutMs = 5000;
    private int readTimeoutMs = 30000;
    private long pollIntervalMs = 1500;
    private int maxPollAttempts = 40;
    private int deleteRetryCount = 2;

    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank();
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        if (baseUrl != null && !baseUrl.isBlank()) {
            this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        }
    }

    public List<String> getSpeechModels() {
        return speechModels;
    }

    public void setSpeechModels(List<String> speechModels) {
        if (speechModels != null && !speechModels.isEmpty()) {
            this.speechModels = List.copyOf(speechModels);
        }
    }

    public String getLanguageCode() {
        return languageCode;
    }

    public void setLanguageCode(String languageCode) {
        if (languageCode != null && !languageCode.isBlank()) {
            this.languageCode = languageCode.trim();
        }
    }

    public int getConnectTimeoutMs() {
        return connectTimeoutMs;
    }

    public void setConnectTimeoutMs(int connectTimeoutMs) {
        this.connectTimeoutMs = Math.max(100, connectTimeoutMs);
    }

    public int getReadTimeoutMs() {
        return readTimeoutMs;
    }

    public void setReadTimeoutMs(int readTimeoutMs) {
        this.readTimeoutMs = Math.max(100, readTimeoutMs);
    }

    public long getPollIntervalMs() {
        return pollIntervalMs;
    }

    public void setPollIntervalMs(long pollIntervalMs) {
        this.pollIntervalMs = Math.max(0, pollIntervalMs);
    }

    public int getMaxPollAttempts() {
        return maxPollAttempts;
    }

    public void setMaxPollAttempts(int maxPollAttempts) {
        this.maxPollAttempts = Math.max(1, maxPollAttempts);
    }

    public int getDeleteRetryCount() {
        return deleteRetryCount;
    }

    public void setDeleteRetryCount(int deleteRetryCount) {
        this.deleteRetryCount = Math.max(0, deleteRetryCount);
    }
}
