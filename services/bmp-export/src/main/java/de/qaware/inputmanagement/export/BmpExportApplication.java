package de.qaware.inputmanagement.export;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Hosts the job worker that exports routed documents as Avro to Kafka (schema from the Schema Registry).
 * Deploys nothing: the process {@code document-routing} is owned and deployed by {@code document-service}.
 */
@SpringBootApplication
public class BmpExportApplication {

    public static void main(String[] args) {
        SpringApplication.run(BmpExportApplication.class, args);
    }
}
