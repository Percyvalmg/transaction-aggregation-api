package com.percyvalmasuku.txagg.categoriser.archfixture.adapter.in;

import java.util.Date;
import java.util.function.Supplier;

class InboundReferencesDateConstructor {
    Supplier<Date> now = Date::new;
}
