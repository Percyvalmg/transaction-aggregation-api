package com.percyvalmasuku.txagg.categoriser.archfixture.application;

import java.math.BigDecimal;

class ApplicationCallsDoubleValue {
    boolean isLarge(BigDecimal amount) {
        return amount.doubleValue() > 1000;
    }
}
