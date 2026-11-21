package com.percyvalmasuku.txagg.query.domain;

import java.time.LocalDate;

/** A sum over one business date in one currency, as the daily rollups give it. */
interface Daily {

    String currency();

    LocalDate businessDate();
}
