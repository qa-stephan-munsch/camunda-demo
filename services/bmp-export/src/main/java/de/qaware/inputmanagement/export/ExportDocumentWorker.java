package de.qaware.inputmanagement.export;

import io.camunda.client.annotation.JobWorker;
import io.camunda.client.annotation.Variable;
import org.apache.avro.generic.GenericRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Job worker for step E of the {@code document-routing} process, "Export document".
 * Builds a {@link DocumentExport} from the process variables and publishes it as an Avro record to the
 * export topic, key = filename (none if the document has no filename). The {@code KafkaAvroSerializer}
 * encodes it with the schema registered under {@code documents-export-value}.
 * The job completes only after Kafka has acknowledged the message. If Kafka or the Schema Registry is
 * down, or no schema is registered, the job fails and the engine retries it.
 */
@Component
public class ExportDocumentWorker {

    private static final Logger LOG = LoggerFactory.getLogger(ExportDocumentWorker.class);
    private static final long SEND_TIMEOUT_SECONDS = 10;

    private final KafkaTemplate<String, GenericRecord> kafka;
    private final String topic;
    private final Clock clock;
    private final DocumentExportRecords records = new DocumentExportRecords();

    public ExportDocumentWorker(KafkaTemplate<String, GenericRecord> kafka,
                                @Value("${bmp-export.topic}") String topic,
                                Clock clock) {
        this.kafka = kafka;
        this.topic = topic;
        this.clock = clock;
    }

    @JobWorker(type = "export-document")
    public void exportDocument(
            @Variable(optional = true) String filename,
            @Variable(optional = true) String headline,
            @Variable String category,
            @Variable Map<String, Object> routing) throws InterruptedException {
        DocumentExport document = new DocumentExport(filename, headline, category,
                (String) routing.get("route"), (String) routing.get("priority"), Instant.now(clock));
        GenericRecord value = records.toRecord(document);
        try {
            kafka.send(topic, filename, value).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            throw new IllegalStateException("Publishing " + filename + " to " + topic + " failed", e);
        }
        LOG.info("Exported {} to {}", filename, topic);
    }
}
