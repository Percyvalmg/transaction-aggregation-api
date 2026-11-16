package com.percyvalmasuku.txagg.ingestion.config;

import com.percyvalmasuku.txagg.ingestion.application.FetchSourceForCustomer;
import com.percyvalmasuku.txagg.ingestion.application.IngestionStore;
import com.percyvalmasuku.txagg.ingestion.application.TransactionSource;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the ingestion unit of work with every {@link TransactionSource} adapter in the context. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(IngestionProperties.class)
public class IngestionConfig {

    @Bean
    FetchSourceForCustomer fetchSourceForCustomer(
            IngestionStore store,
            ObjectProvider<TransactionSource> sources,
            Clock clock,
            IngestionProperties properties) {
        return new FetchSourceForCustomer(
                store, sources.orderedStream().toList(), clock, properties.cursorLease());
    }
}
