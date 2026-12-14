# Architecture

## Components

```mermaid
flowchart LR
    subgraph kafka["Kafka (Docker)"]
        IN[("documents-in")]
        OUT[("documents-out")]
        EXP[("documents-export")]
    end
    subgraph c8run["Camunda 8 (c8run)"]
        CR["Connectors runtime<br/>localhost:8086"]
        Z["Zeebe engine<br/>process document-routing<br/>decision routingDecision"]
    end
    DS["document-service<br/>(Spring Boot)"]
    BE["bmp-export<br/>(Spring Boot)"]

    IN -- "consumes" --> CR
    CR -- "starts an instance" --> Z
    Z -- "B, C or D: Kafka connector job" --> CR
    CR -- "publishes" --> OUT
    Z -- "A: job classify-document" --> DS
    DS -- "category" --> Z
    DS -. "deploys on startup" .-> Z
    Z -- "E: job export-document" --> BE
    BE -- "publishes Avro" --> EXP
    BE -- "looks up schema" --> SR[("Schema Registry<br/>localhost:8081")]
    UI["Kafka UI"] -- "shows, edits schemas" --> SR
```

The engine evaluates the decision table itself ("Determine route"); no job is involved.

| Component | Runs where | Role |
|---|---|---|
| **Zeebe engine** | c8run (`c8ctl cluster start`), `localhost:8080` / `26500` | Executes `document-routing` and evaluates `routingDecision`, keeps the state of every instance |
| **Connectors runtime** | c8run, `localhost:8086` | Runs the Kafka connectors of the model: consumes `documents-in` and starts instances; completes the jobs of B, C and D by publishing to `documents-out` |
| **`document-service`** | Spring Boot, started by `demo/run-demo.sh` | Deploys `document-routing` and `routing-decision.dmn` on startup; job worker `classify-document` |
| **`bmp-export`** | Spring Boot, started by `demo/run-demo.sh` | Job worker `export-document`: publishes the result as Avro to `documents-export` (Spring Kafka, `KafkaAvroSerializer`). Deploys nothing, registers no schemas |
| **Kafka** | Docker (`demo/docker-compose.yml`), `localhost:9092` | Topics `documents-in`, `documents-out`, `documents-export` |
| **Schema Registry** | Docker (Confluent `cp-schema-registry`), `localhost:8081` | Stores the Avro schema under the subject `documents-export-value` (in the Kafka topic `_schemas`) |
| **Kafka UI** | Docker, http://localhost:8090 | Produce and read messages in the browser; connected to the Schema Registry, so it shows and edits schemas and decodes Avro messages |

**Who does what:** the model says *what* happens and in which order. The connectors runtime does the
Kafka work; it reads its configuration (server, topic, message) from the model. The engine evaluates
the decision table itself. Only steps A and E are our own code. Nobody calls anybody directly: the engine hands out jobs, and workers and connectors pick them up.

**Process ownership:** `document-service` deploys everything under
`src/main/resources/processes/` on startup (`@Deployment(resources = "classpath*:/processes/**/*")`).
The model, its decision table, its worker and its tests live in one module.

## Process: document-routing

| Step | Element id | Type | What happens |
|---|---|---|---|
| Document received | `StartEvent_DocumentReceived` | Message start event, **Kafka inbound connector** | Consumes `documents-in` (consumer group `document-routing`, from the earliest offset). One instance per Kafka message; the result expression copies `filename`, `headline`, `content` into process variables |
| A: Classify document | `ClassifyDocument` | Service task, job type `classify-document` | Worker in `document-service` sets `category` (`invoice` / `complaint` / `other`) and `urgent` (`true` / `false`) |
| Determine route | `DetermineRoute` | Business rule task → decision `routingDecision` | Sets `routing` = `{route, priority}` from `category` and `urgent` |
| Which route? | `Gateway_Route` | Exclusive gateway | `=routing.route = "accounting"` → B; `=routing.route = "customer-service"` → D; default flow → C |
| B: Forward to accounting | `ForwardToAccounting` | Service task, **Kafka outbound connector** | Publishes the result to `documents-out` |
| D: Forward to customer service | `ForwardToCustomerService` | Service task, **Kafka outbound connector** | Publishes the result to `documents-out` |
| C: Forward to general inbox | `ForwardToGeneralInbox` | Service task, **Kafka outbound connector** | Publishes the result to `documents-out` |
| E: Export document | `ExportDocument` | Service task, job type `export-document` | Worker in `bmp-export` publishes the result as Avro to `documents-export`; the job completes once Kafka has acknowledged |
| Document routed | `EndEvent_DocumentRouted` | End event | |

The Kafka server (`localhost:9092`) and the topic names are written directly in the model, so you see
them in the Modeler's properties panel. A real project would use connector secrets
(`{{secrets.KAFKA_SERVERS}}`) instead.

## Decision: routingDecision

`routing-decision.dmn`, hit policy FIRST (top to bottom, the first matching rule wins):

| category | urgent | → route | → priority |
|---|---|---|---|
| `"invoice"` | `true` | `"accounting"` | `"high"` |
| `"invoice"` | `-` | `"accounting"` | `"normal"` |
| `"complaint"` | `true` | `"customer-service"` | `"high"` |
| `"complaint"` | `-` | `"customer-service"` | `"normal"` |
| `-` (anything, also missing) | `-` | `"general-inbox"` | `"normal"` |

The order matters: the specific rows (`urgent = true`) come before the general ones (`-`), and the
catch-all comes last. `-` also matches a missing value, so a document without `urgent` is treated as
not urgent.

The table has two output columns, so the business rule task stores an object in `routing`
(`resultVariable="routing"`): `routing.route` and `routing.priority`. The gateway follows
`routing.route`; B, C and D put both values into the result message, so route names and priorities
exist in exactly one place. To change where invoices go, change one cell; to add a category, add rules
above the catch-all (and a path in the model if it needs its own destination).

## Messages

### Input: `documents-in`

```json
{ "filename": "invoice-acme.txt", "headline": "Invoice 4711", "content": "Dear customer, please pay …" }
```

All fields are optional for the process: missing fields become `null`, and the document is classified
as `other`. A message that isn't JSON at all also starts an instance with empty fields. The fields
must be text, though: JSON that isn't an object (an array) or has a nested field gets an incident at
"Classify document" ([pitfalls](pitfalls.md#messages-that-arent-json-objects)).

### Output: `documents-out`

Key: `filename`. Value, the same shape from B, C and D:

```json
{ "filename": "invoice-acme-reminder.txt", "headline": "DRINGEND: Rechnung 4711, zweite Mahnung",
  "category": "invoice", "routedTo": "accounting", "priority": "high" }
```

| Field | Meaning |
|---|---|
| `filename`, `headline` | Copied from the input |
| `category` | Result of step A: `invoice`, `complaint` or `other` |
| `routedTo` | From the decision, which path the document took: `accounting` (B), `customer-service` (D) or `general-inbox` (C) |
| `priority` | From the decision: `high` or `normal` |

### Export: `documents-export`

Key: `filename` (none if the document has no filename). Value: the record `DocumentExport`
(`services/bmp-export/src/main/resources/avro/document-export.avsc`) in the **Confluent wire format**:
a magic byte `0`, the 4-byte schema id from the Schema Registry, then the record in Avro binary. It
isn't text; Kafka UI decodes it with the registry and shows it as JSON:

```json
{ "filename": {"string": "invoice-acme-reminder.txt"}, "headline": {"string": "DRINGEND: Rechnung 4711, zweite Mahnung"},
  "category": "invoice", "routedTo": "accounting", "priority": "high", "exportedAt": "2026-12-09T07:17:24.545Z" }
```

- `filename` and `headline` are optional (union `["null", "string"]`); Kafka UI shows a value wrapped in
  its type, `{"string": "…"}`, and a missing value as `null`.
- `exportedAt` is a `timestamp-millis`: when step E ran (UTC).
- `category`, `routedTo`, `priority` are required strings, with the same meaning as on `documents-out`.

Consumers read it with `KafkaAvroDeserializer` and the same `schema.registry.url`.

**Who registers the schema.** `bmp-export` runs with `auto.register.schemas=false` and
`use.latest.version=true`: it encodes with the latest schema under `documents-export-value` and never
registers one. In the target setup, schemas are registered in Kafka UI (or by CI); in the demo,
`demo/run-demo.sh` registers `document-export.avsc` with the Confluent Maven plugin
(`./mvnw -pl services/bmp-export schema-registry:register`) before the services start. Registering an
unchanged schema again keeps its id; an incompatible change is rejected by the registry (compatibility
`BACKWARD`, the default).

**When it fails.** If Kafka or the Schema Registry is unreachable, or no schema is registered, the job
fails, the engine retries it, and after the last retry there is an incident at "Export document".

## Simulated behaviour

`DocumentClassifier` stands in for a real classifier (ML model, LLM, IDP service). It looks at headline
and content together, case-insensitive:

| Result | Keywords |
|---|---|
| `category = "invoice"` | "invoice", "rechnung" (checked first, so "Beschwerde über die Rechnung" is an invoice) |
| `category = "complaint"` | "complaint", "beschwerde", "reklamation" |
| `category = "other"` | none of the above |
| `urgent = true` | "urgent", "dringend" |

"Accounting", "customer service" and "general inbox" are just route names from the decision table;
whoever consumes `documents-out` would act on `routedTo` and `priority`.
