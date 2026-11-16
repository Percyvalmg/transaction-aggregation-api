package com.percyvalmasuku.txagg.categoriser.archfixture.application;

import java.time.LocalDate;
import java.time.ZoneId;

class ApplicationReadsLocalDate {
    LocalDate today() {
        return LocalDate.now(ZoneId.of("Africa/Johannesburg"));
    }
}
