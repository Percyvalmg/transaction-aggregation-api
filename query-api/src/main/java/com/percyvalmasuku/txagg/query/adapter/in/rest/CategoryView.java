package com.percyvalmasuku.txagg.query.adapter.in.rest;

/**
 * A category or category group of the taxonomy. Null on every transaction until categorisation
 * arrives (Epic 3), which then fills it without changing the schema.
 *
 * @param code the taxonomy code
 * @param name its display name
 */
public record CategoryView(String code, String name) {}
