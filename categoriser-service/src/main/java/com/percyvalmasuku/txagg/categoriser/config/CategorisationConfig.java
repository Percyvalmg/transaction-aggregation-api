package com.percyvalmasuku.txagg.categoriser.config;

import com.percyvalmasuku.txagg.categoriser.adapter.out.persistence.TaxonomySeed;
import com.percyvalmasuku.txagg.categoriser.application.RulesetRepository;
import com.percyvalmasuku.txagg.categoriser.domain.CategorisationChain;
import com.percyvalmasuku.txagg.categoriser.domain.CategorisationStrategy;
import com.percyvalmasuku.txagg.categoriser.domain.KeywordStrategy;
import com.percyvalmasuku.txagg.categoriser.domain.MccStrategy;
import com.percyvalmasuku.txagg.categoriser.domain.Ruleset;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The taxonomy copy and the strategy chain (AD-7, AD-8). Rules change only by migration, that is by
 * a release, so they are read once at start-up. Every {@link CategorisationStrategy} bean joins the
 * chain: a new strategy is added by declaring its bean, with no change here.
 */
@Configuration(proxyBeanMethods = false)
public class CategorisationConfig {

    private static final Logger LOG = LoggerFactory.getLogger(CategorisationConfig.class);

    /** Spring Boot hands this migration to Flyway with the SQL ones. */
    @Bean
    TaxonomySeed taxonomySeed() {
        return new TaxonomySeed();
    }

    @Bean
    Ruleset ruleset(RulesetRepository repository) {
        Ruleset ruleset = repository.current();
        LOG.info("Ruleset version {} loaded: {} MCC mappings, {} keyword rules",
                ruleset.version(), ruleset.mccMapping().size(), ruleset.keywordRules().size());
        return ruleset;
    }

    @Bean
    MccStrategy mccStrategy(Ruleset ruleset) {
        return new MccStrategy(ruleset.mccMapping());
    }

    @Bean
    KeywordStrategy keywordStrategy(Ruleset ruleset) {
        return new KeywordStrategy(ruleset.keywordRules());
    }

    @Bean
    CategorisationChain categorisationChain(List<CategorisationStrategy> strategies, Ruleset ruleset) {
        return new CategorisationChain(strategies, ruleset.version());
    }
}
