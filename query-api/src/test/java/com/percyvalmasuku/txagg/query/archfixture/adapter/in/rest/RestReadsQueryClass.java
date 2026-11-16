package com.percyvalmasuku.txagg.query.archfixture.adapter.in.rest;

import com.percyvalmasuku.txagg.query.archfixture.adapter.out.persistence.SomeQuery;

/** Allowed in query-api: a read endpoint calls a query class directly. */
class RestReadsQueryClass {
    SomeQuery query;
}
