package com.percyvalmasuku.txagg.categoriser.application;

import com.percyvalmasuku.txagg.categoriser.domain.Ruleset;

/** Where the global rules are kept. */
public interface RulesetRepository {

    /**
     * The current rules with their version, read together.
     *
     * @throws IllegalStateException when a rule names a category the taxonomy does not have
     */
    Ruleset current();
}
