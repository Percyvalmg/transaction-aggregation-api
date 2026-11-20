package com.percyvalmasuku.txagg.categoriser.domain;

/**
 * The positions in the strategy chain, lowest first (AD-7). The gaps leave room for a new strategy
 * between two existing ones.
 */
public final class StrategyOrder {

    /**
     * Reserved for per-customer merchant rules, ahead of the global rules so that a customer's own
     * rule wins. Not built: no strategy takes this slot yet.
     */
    public static final int PER_CUSTOMER_MERCHANT_RULES = 100;

    /** The global MCC mapping, for a transaction with a merchant category code. */
    public static final int MCC = 200;

    /** The global keyword rules, for a transaction without a merchant category code. */
    public static final int KEYWORD = 300;

    /** The fallback: always last, always matches. */
    public static final int FALLBACK = Integer.MAX_VALUE;

    private StrategyOrder() {}
}
