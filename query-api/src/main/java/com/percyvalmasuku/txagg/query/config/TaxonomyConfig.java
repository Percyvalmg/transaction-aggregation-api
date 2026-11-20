package com.percyvalmasuku.txagg.query.config;

import com.percyvalmasuku.txagg.query.adapter.out.persistence.TaxonomySeed;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The taxonomy copy (AD-8): Spring Boot hands this migration to Flyway with the SQL ones. */
@Configuration(proxyBeanMethods = false)
public class TaxonomyConfig {

    @Bean
    TaxonomySeed taxonomySeed() {
        return new TaxonomySeed();
    }
}
