package com.percyvalmasuku.txagg.categoriser.domain;

import java.util.Optional;

/**
 * One way of deciding a category (AD-7). The {@link CategorisationChain} asks its strategies in
 * ascending {@link #order()}; the first that matches decides, and the fallback is always last. A
 * new strategy takes part by being registered with the chain, with no change to the others.
 */
public interface CategorisationStrategy {

    /** The position in the chain; {@link StrategyOrder} lists the slots in use. */
    int order();

    /**
     * The category this strategy decides for the transaction, or empty when the strategy does not
     * apply or none of its rules matches.
     */
    Optional<CategoryMatch> categorise(TransactionToCategorise transaction);
}
