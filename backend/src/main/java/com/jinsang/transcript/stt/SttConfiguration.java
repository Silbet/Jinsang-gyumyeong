package com.jinsang.transcript.stt;

import com.jinsang.recording.OriginalAudioStorage;
import com.jinsang.transcript.audio.AudioStorage;
import java.net.URI;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@EnableScheduling
@EnableConfigurationProperties(AssemblyAiProperties.class)
public class SttConfiguration {
    @Bean
    AudioStorage audioStorage(OriginalAudioStorage originals) {
        return originals::loadOriginalAudio;
    }

    @Bean
    SttClient sttClient(AssemblyAiProperties properties, ExternalCleanup cleanup) {
        return new AssemblyAiSttClient(client(properties), properties, Thread::sleep, cleanup);
    }

    @Bean
    ExternalCleanup externalCleanup(AssemblyAiProperties properties, JdbcTemplate jdbc) {
        return new ExternalCleanup(jdbc, client(properties), properties);
    }

    private RestClient client(AssemblyAiProperties properties) {
        URI endpoint = URI.create(properties.getBaseUrl());
        if (!"https".equalsIgnoreCase(endpoint.getScheme()) || endpoint.getHost() == null
                || endpoint.getUserInfo() != null || endpoint.getRawQuery() != null || endpoint.getFragment() != null) {
            throw new IllegalArgumentException("AssemblyAI requires an HTTPS base URL");
        }
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(properties.getConnectTimeoutMs()));
        factory.setReadTimeout(Duration.ofMillis(properties.getReadTimeoutMs()));
        return RestClient.builder()
                .requestFactory(factory)
                .build();
    }

}
