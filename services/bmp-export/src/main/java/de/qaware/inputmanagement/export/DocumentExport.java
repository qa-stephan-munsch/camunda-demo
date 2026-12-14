package de.qaware.inputmanagement.export;

import java.time.Instant;
import java.util.Objects;

/**
 * One exported document, field for field the record {@code DocumentExport} in {@code avro/document-export.avsc}.
 * {@code filename} and {@code headline} are optional: they come from the
 * Kafka message that started the instance, which may lack them.
 */
public record DocumentExport(String filename, String headline, String category, String routedTo,
                             String priority, Instant exportedAt) {

    public DocumentExport {
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(routedTo, "routedTo");
        Objects.requireNonNull(priority, "priority");
        Objects.requireNonNull(exportedAt, "exportedAt");
    }
}
