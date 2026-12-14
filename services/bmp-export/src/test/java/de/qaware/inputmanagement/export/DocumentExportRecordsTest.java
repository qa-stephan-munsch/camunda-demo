package de.qaware.inputmanagement.export;

import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class DocumentExportRecordsTest {

    private static final Instant EXPORTED_AT = Instant.parse("2026-12-08T10:15:30Z");

    private final DocumentExportRecords records = new DocumentExportRecords();

    @Test
    void fillsEveryFieldOfTheSchema() {
        GenericRecord record = records.toRecord(new DocumentExport("invoice.txt", "Rechnung 4711", "invoice",
                "accounting", "normal", EXPORTED_AT));

        assertThat(record.get("filename")).isEqualTo("invoice.txt");
        assertThat(record.get("headline")).isEqualTo("Rechnung 4711");
        assertThat(record.get("category")).isEqualTo("invoice");
        assertThat(record.get("routedTo")).isEqualTo("accounting");
        assertThat(record.get("priority")).isEqualTo("normal");
        assertThat(record.get("exportedAt")).isEqualTo(EXPORTED_AT.toEpochMilli());
        assertThat(GenericData.get().validate(records.schema(), record)).isTrue();
    }

    @Test
    void missingFilenameAndHeadlineAreValid() {
        GenericRecord record = records.toRecord(new DocumentExport(null, null, "other", "general-inbox", "normal",
                EXPORTED_AT));

        assertThat(record.get("filename")).isNull();
        assertThat(record.get("headline")).isNull();
        assertThat(GenericData.get().validate(records.schema(), record)).isTrue();
    }

    @Test
    void rejectsDocumentWithoutRequiredField() {
        assertThatNullPointerException()
                .isThrownBy(() -> new DocumentExport("x.txt", null, null, "accounting", "normal", EXPORTED_AT))
                .withMessage("category");
    }
}
