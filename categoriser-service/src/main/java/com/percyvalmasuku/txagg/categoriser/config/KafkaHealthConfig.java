package com.percyvalmasuku.txagg.categoriser.config;

import java.time.Duration;
import java.util.Map;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring Boot has no Kafka health indicator, so the service supplies one for readiness (AD-14).
 */
@Configuration(proxyBeanMethods = false)
public class KafkaHealthConfig {

    @Bean
    KafkaHealthIndicator kafkaHealthIndicator(
            @Value("${spring.kafka.bootstrap-servers}") String bootstrapServers,
            @Value("${txagg.kafka.health-timeout:2s}") Duration timeout) {
        int timeoutMs = Math.toIntExact(timeout.toMillis());
        Admin admin = Admin.create(Map.of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                AdminClientConfig.CLIENT_ID_CONFIG, "txagg-categoriser-health",
                AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, timeoutMs,
                AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, timeoutMs));
        return new KafkaHealthIndicator(admin, timeout);
    }
}
