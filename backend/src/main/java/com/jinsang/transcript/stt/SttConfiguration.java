package com.jinsang.transcript.stt;

import com.jinsang.transcript.TranscriptDomainException;
import com.jinsang.transcript.audio.AudioStorage;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(AssemblyAiProperties.class)
public class SttConfiguration {

    @Bean
    SttClient sttClient(AssemblyAiProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(properties.getConnectTimeoutMs()));
        factory.setReadTimeout(Duration.ofMillis(properties.getReadTimeoutMs()));
        RestClient restClient = RestClient.builder()
                .requestFactory(factory)
                .build();
        return new AssemblyAiSttClient(restClient, properties);
    }

    @Bean
    @ConditionalOnMissingBean(AudioStorage.class)
    AudioStorage unconfiguredAudioStorage() {
        return recordId -> {
            throw new TranscriptDomainException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AUDIO_STORAGE_UNAVAILABLE",
                    "Original audio storage is not configured");
        };
    }
}
