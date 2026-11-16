package com.percyvalmasuku.txagg.categoriser;

import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class CategoriserServiceApplication {

    /** Avro instantiates generated classes only from the packages listed in this property. */
    static final String AVRO_SERIALIZABLE_PACKAGES = "org.apache.avro.SERIALIZABLE_PACKAGES";

    public static void main(String[] args) {
        System.setProperty(AVRO_SERIALIZABLE_PACKAGES, TransactionIngested.class.getPackageName());
        SpringApplication.run(CategoriserServiceApplication.class, args);
    }
}
