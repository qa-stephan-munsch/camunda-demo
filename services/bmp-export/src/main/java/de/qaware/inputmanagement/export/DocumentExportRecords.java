package de.qaware.inputmanagement.export;

import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

/**
 * Turns a {@link DocumentExport} into an Avro {@link GenericRecord} of the schema
 * {@code avro/document-export.avsc}. Encoding is left to the {@code KafkaAvroSerializer}, which writes
 * Avro binary and checks the record against the schema registered in the Schema Registry.
 * The schema file in this service is the source the registry is fed from, not a copy that wins over it.
 */
public class DocumentExportRecords {

    public static final String SCHEMA_RESOURCE = "/avro/document-export.avsc";

    private final Schema schema = loadSchema();

    public Schema schema() {
        return schema;
    }

    public GenericRecord toRecord(DocumentExport document) {
        GenericRecord record = new GenericData.Record(schema);
        record.put("filename", document.filename());
        record.put("headline", document.headline());
        record.put("category", document.category());
        record.put("routedTo", document.routedTo());
        record.put("priority", document.priority());
        record.put("exportedAt", document.exportedAt().toEpochMilli());
        return record;
    }

    private static Schema loadSchema() {
        try (InputStream in = DocumentExportRecords.class.getResourceAsStream(SCHEMA_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("Avro schema not found on the classpath: " + SCHEMA_RESOURCE);
            }
            return new Schema.Parser().parse(in);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read Avro schema " + SCHEMA_RESOURCE, e);
        }
    }
}
