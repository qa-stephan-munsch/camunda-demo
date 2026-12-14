package de.qaware.inputmanagement.export;

import io.confluent.kafka.schemaregistry.avro.AvroSchema;
import io.confluent.kafka.schemaregistry.testutil.MockSchemaRegistry;
import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.confluent.kafka.serializers.KafkaAvroSerializer;
import org.apache.avro.generic.GenericRecord;
import org.apache.kafka.common.errors.SerializationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * The serializer settings of {@code application.yaml} against an in-memory Schema Registry
 * ({@code mock://}): the service only uses a registered schema and never registers one itself.
 */
class AvroSerializationTest {

    private static final String SCOPE = "bmp-export-test";
    private static final String TOPIC = "documents-export";
    private static final String SUBJECT = TOPIC + "-value";
    private static final Map<String, Object> CONFIG = Map.of(
            "schema.registry.url", "mock://" + SCOPE,
            "auto.register.schemas", false,
            "use.latest.version", true);

    private final DocumentExportRecords records = new DocumentExportRecords();
    private final GenericRecord record = records.toRecord(new DocumentExport("invoice.txt", null, "invoice",
            "accounting", "high", Instant.parse("2026-12-08T10:15:30Z")));

    @AfterEach
    void dropRegistry() {
        MockSchemaRegistry.dropScope(SCOPE);
    }

    @Test
    void writesAvroBinaryWithSchemaIdThatConsumersCanDecode() throws Exception {
        int schemaId = MockSchemaRegistry.getClientForScope(SCOPE).register(SUBJECT, new AvroSchema(records.schema()));

        byte[] bytes;
        try (KafkaAvroSerializer serializer = new KafkaAvroSerializer()) {
            serializer.configure(CONFIG, false);
            bytes = serializer.serialize(TOPIC, record);
        }

        // Confluent wire format: magic byte 0, 4-byte schema id, Avro binary
        assertThat(bytes[0]).isZero();
        assertThat(java.nio.ByteBuffer.wrap(bytes, 1, 4).getInt()).isEqualTo(schemaId);

        try (KafkaAvroDeserializer deserializer = new KafkaAvroDeserializer()) {
            deserializer.configure(CONFIG, false);
            GenericRecord decoded = (GenericRecord) deserializer.deserialize(TOPIC, bytes);
            assertThat(decoded.get("filename")).hasToString("invoice.txt");
            assertThat(decoded.get("headline")).isNull();
            assertThat(decoded.get("priority")).hasToString("high");
        }
    }

    @Test
    void failsWhenNoSchemaIsRegistered() {
        try (KafkaAvroSerializer serializer = new KafkaAvroSerializer()) {
            serializer.configure(CONFIG, false);
            assertThatExceptionOfType(SerializationException.class)
                    .isThrownBy(() -> serializer.serialize(TOPIC, record));
        }
    }
}
