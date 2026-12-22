package com.jinsang.work;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
class RecordScheduling {
    // Dispatch and reconciliation only submit work or inspect DB state.
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        return scheduler("record-schedule-");
    }

    @Bean
    ThreadPoolTaskScheduler cleanupScheduler() {
        return scheduler("external-cleanup-");
    }

    private ThreadPoolTaskScheduler scheduler(String prefix) {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix(prefix);
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }
}
