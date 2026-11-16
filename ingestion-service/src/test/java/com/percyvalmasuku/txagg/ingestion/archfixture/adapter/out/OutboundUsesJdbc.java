package com.percyvalmasuku.txagg.ingestion.archfixture.adapter.out;

import java.sql.Connection;

/** Allowed: JDBC belongs in an outbound adapter. */
class OutboundUsesJdbc {
    Connection connection;
}
