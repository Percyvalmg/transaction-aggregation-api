package com.percyvalmasuku.txagg.query.adapter.in.rest;

/**
 * A category or category group of the taxonomy, as a transaction shows it. Null on a transaction
 * awaiting categorisation.
 *
 * @param code the taxonomy code
 * @param name its display name
 */
public record CategoryView(String code, String name) {}
