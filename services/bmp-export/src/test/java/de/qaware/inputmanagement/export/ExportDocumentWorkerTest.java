package de.qaware.inputmanagement.export;

import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ExportDocumentWorkerTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-08T10:15:30Z"), ZoneOffset.UTC);

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, GenericRecord> kafka = mock(KafkaTemplate.class);

    private final ExportDocumentWorker worker = new ExportDocumentWorker(kafka, "documents-export", CLOCK);

    @Test
    void publishesAvroRecordKeyedByFilename() throws Exception {
        when(kafka.send(any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        worker.exportDocument("invoice.txt", "Rechnung 4711", "invoice",
                Map.of("route", "accounting", "priority", "high"));

        ArgumentCaptor<GenericRecord> value = ArgumentCaptor.forClass(GenericRecord.class);
        verify(kafka).send(eq("documents-export"), eq("invoice.txt"), value.capture());
        assertThat(value.getValue().get("routedTo")).isEqualTo("accounting");
        assertThat(value.getValue().get("priority")).isEqualTo("high");
        assertThat(value.getValue().get("exportedAt")).isEqualTo(CLOCK.millis());
    }

    @Test
    void failsTheJobWhenKafkaDoesNotAcknowledge() {
        when(kafka.send(eq("documents-export"), any(), any()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")));

        assertThatIllegalStateException()
                .isThrownBy(() -> worker.exportDocument("invoice.txt", null, "invoice",
                        Map.of("route", "accounting", "priority", "normal")))
                .withMessageContaining("invoice.txt");
    }
}
