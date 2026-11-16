package com.percyvalmasuku.txagg.query;

import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class QueryApiApplication {

    /** Avro instantiates generated classes only from the packages listed in this property. */
    static final String AVRO_SERIALIZABLE_PACKAGES = "org.apache.avro.SERIALIZABLE_PACKAGES";

    public static void main(String[] args) {
        System.setProperty(AVRO_SERIALIZABLE_PACKAGES, TransactionIngested.class.getPackageName());
        SpringApplication.run(QueryApiApplication.class, args);
    }
}
