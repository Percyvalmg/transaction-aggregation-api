package com.percyvalmasuku.txagg.ingestion.archfixture.adapter.in;

import java.util.Date;
import java.util.function.Supplier;

class InboundReferencesDateConstructor {
    Supplier<Date> now = Date::new;
}
