# Agents Documentation

This document describes the main processing agents (components) in the FDK Resource Service that handle different aspects of resource management, event processing, and graph operations.

## Overview

The FDK Resource Service is built on a microservices architecture with multiple specialized agents that work together to:
- Consume and process Kafka events for various resource types
- Store and retrieve RDF resources in multiple formats
- Build and manage union graphs that combine multiple resource graphs
- Provide REST APIs for accessing resources

## Core Agents

### 1. KafkaConsumer

**Location**: `src/main/kotlin/no/fdk/resourceservice/kafka/KafkaConsumer.kt`

**Purpose**: Consumes events from Kafka topics and routes them to appropriate handlers.

**Responsibilities**:
- Listens to multiple Kafka topics for different resource types:
  - Concepts (`app.kafka.topics.concept`)
  - Datasets (`app.kafka.topics.dataset`)
  - Data Services (`app.kafka.topics.data-service`)
  - Information Models (`app.kafka.topics.information-model`)
  - Services (`app.kafka.topics.service`)
  - Events (`app.kafka.topics.event`)
  - RDF Parse events (`app.kafka.topics.rdf-parse`)
- Extracts and validates event data from Avro GenericRecords
- Handles event deserialization and type conversion
- Routes events to `CircuitBreakerService` for processing
- Extracts both `graph` (resource RDF) and `catalogGraph` (catalog metadata) from events
- Manages Kafka acknowledgment (ack/nack) based on processing success
- Runs with concurrency of 4 threads per topic for parallel processing

**Key Methods**:
- `handleConceptEvent()` - Processes concept events
- `handleDatasetEvent()` - Processes dataset events
- `handleDataServiceEvent()` - Processes data service events
- `handleInformationModelEvent()` - Processes information model events
- `handleServiceEvent()` - Processes service events
- `handleEventEvent()` - Processes event events
- `handleRdfParseEvent()` - Processes RDF parse events

**Error Handling**:
- Invalid or malformed events are acknowledged and skipped
- Processing failures trigger nack (negative acknowledgment) for retry
- Logs errors for monitoring and debugging

---

### 2. CircuitBreakerService

**Location**: `src/main/kotlin/no/fdk/resourceservice/service/CircuitBreakerService.kt`

**Purpose**: Processes Kafka events with circuit breaker pattern for resilience and fault tolerance.

**Responsibilities**:
- Processes resource events with circuit breaker protection
- Handles two types of events:
- **REASONED events**: Stores resource graph data (`graph`) and catalog graph data (`catalogGraph`) separately
- **REMOVED events**: Marks resources as deleted
- Validates timestamps to prevent processing outdated events
- Converts and stores RDF data in the database
- Records metrics for monitoring (timers, counters)
- Manages transactions for data consistency

**Key Methods**:
- `handleRdfParseEvent()` - Processes parsed RDF data (JSON format)
- `handleConceptEvent()` - Processes concept events
- `handleDatasetEvent()` - Processes dataset events
- `handleDataServiceEvent()` - Processes data service events
- `handleInformationModelEvent()` - Processes information model events
- `handleServiceEvent()` - Processes service events
- `handleEventEvent()` - Processes event events
- `processResourceEvent()` - Common processing logic for resource events

**Circuit Breaker Configuration**:
- Separate circuit breakers for each resource type consumer
- Prevents cascading failures when downstream services are unavailable
- Automatic recovery when services become available again

**Metrics**:
- `store_resource_json` - Timer for JSON storage operations
- `store_resource_jsonld` - Timer for JSON-LD storage operations
- `store_resource_json_error` - Counter for JSON storage errors
- `store_resource_jsonld_error` - Counter for JSON-LD storage errors
- `store_resource_graph_data_error` - Counter for graph data storage errors

---

### 3. ResourceService

**Location**: `src/main/kotlin/no/fdk/resourceservice/service/ResourceService.kt`

**Purpose**: Core service for managing resource data storage and retrieval.

**Responsibilities**:
- Stores resources with both JSON and RDF graph representations
- Retrieves resources by ID, URI, or type
- Manages resource timestamps to prevent overwriting newer data
- Handles resource deletion (soft delete via `deleted` flag)
- Provides efficient URI lookup with fallback mechanisms
- Supports filtering and querying by various criteria

**Key Methods**:
- `storeResourceJson()` - Stores parsed JSON representation of resources
- `storeResourceGraphData()` - Stores original RDF graph data from Kafka `graph` field (Turtle format)
- `storeCatalogGraphData()` - Stores catalog RDF from Kafka `catalogGraph` field (dcat:Catalog, dcat:CatalogRecord, skos:Collection)
- `clearCatalogGraphData()` - Clears catalog graph when event has no catalogGraph
- `getResourceJson()` - Retrieves resource as JSON
- `getResourceJsonByUri()` - Retrieves resource by URI
- `getResourceEntityByUri()` - Retrieves resource entity with URI lookup fallbacks
- `getResourceGraphDataByUri()` - Retrieves RDF graph data by URI
- `shouldUpdateResource()` - Checks if resource should be updated based on timestamp
- `markResourceAsDeleted()` - Marks resource as deleted
- `getResourceJsonListSince()` - Gets resources updated since a timestamp

**Data Model**:
- Resources stored in PostgreSQL with JSONB for flexible JSON storage
- Separate columns for:
  - `resource_json` - Parsed JSON representation
  - `resource_graph_data` - Original RDF graph data (Turtle) from Kafka `graph`
  - `catalog_graph_data` - Catalog RDF graph from Kafka `catalogGraph` (dcat:Catalog, dcat:CatalogRecord, skos:Collection)
  - `resource_graph_format` - Format of graph data (TURTLE, JSON_LD, etc.)
  - `uri` - Resource URI for efficient lookup
  - `timestamp` - Processing timestamp
  - `deleted` - Soft delete flag

---

### 4. RdfService

**Location**: `src/main/kotlin/no/fdk/resourceservice/service/RdfService.kt`

**Purpose**: Handles RDF format conversion, content negotiation, and RDF processing.

**Responsibilities**:
- Converts between RDF formats (Turtle, JSON-LD, RDF/XML, N-Triples, N-Quads)
- Handles content negotiation for HTTP requests
- Manages RDF namespace prefixes for different resource types
- Optimizes memory usage for large graphs (union graphs)
- Provides format-specific styling (PRETTY, STANDARD)

**Key Methods**:
- `convertFromFormat()` - Converts from any RDF format to any target format
- `convertFromTurtle()` - Converts Turtle to target format
- `convertFromModel()` - Converts Jena Model to target format
- `convertMergedFromFormats()` - Parses several graphs (e.g. resource + catalog graph) into one model and converts it; used by the `/graph` endpoints when `includeCatalog=true`
- `getBestFormat()` - Determines best format from Accept header
- `getContentType()` - Returns MediaType for RDF format

**Supported Formats**:
- **JSON-LD** (`application/ld+json`) - Default format
- **Turtle** (`text/turtle`)
- **RDF/XML** (`application/rdf+xml`)
- **N-Triples** (`application/n-triples`)
- **N-Quads** (`application/n-quads`)

**Resource-Specific Prefixes**:
- Dataset: DCAT-AP-NO vocabularies
- Data Service: DCAT-AP-NO vocabularies
- Concept: SKOS-AP-NO-Begrep vocabularies
- Information Model: ModellDCAT-AP-NO vocabularies
- Service: CPSV-AP-NO vocabularies
- Event: CPSV-AP-NO vocabularies

---

### 5. UnionGraphService

**Location**: `src/main/kotlin/no/fdk/resourceservice/service/UnionGraphService.kt`

**Purpose**: Thin facade for union graph creation, processing, and lifecycle. Preserves a single
stable API for callers (controllers, `UnionGraphProcessor`, tests) while delegating all actual work
to three collaborator services. Holds no business logic of its own beyond delegation and the
`init` block that wires `UnionGraphMetricsService` to the order repository for gauge callbacks.

**Collaborators it delegates to**:
- **`UnionGraphOrderService`** (`UnionGraphOrderService.kt`) - CRUD/lifecycle for union graph orders:
  `createOrder`, `resetOrderToPending`, `getOrder`, `getAllOrders`, `getAvailableOrders`,
  `getResourceCount`, `updateOrder` (both overloads), `deleteOrder`, plus `lockOrderInNewTransaction`
  and `getOrderInNewTransaction` (used by `UnionGraphBatchProcessor` to lock/fetch orders through the
  Spring proxy so `REQUIRES_NEW` applies). Also owns `validateResourceFilters`.
- **`UnionGraphSnapshotBuilder`** (`UnionGraphSnapshotBuilder.kt`) - Builds union graph snapshots from
  resource graphs: `buildUnionGraph()` and the internal `createSnapshotFromResource()`, plus all RDF
  helpers (parsing, dataset-series detection, DataService graph expansion, catalog graph
  merging/filtering, RDF/XML conversion).
- **`UnionGraphBatchProcessor`** (`UnionGraphBatchProcessor.kt`) - Drives processing: `processOrder()`,
  `processNextBatch()`, `initializeProcessingState()`, and processing-state persistence. Delegates
  snapshot creation to `UnionGraphSnapshotBuilder` and order locking to `UnionGraphOrderService`.

`UnionGraphService.CreateOrderResult` and `UnionGraphService.UpdateFields` remain nested on the
facade (this is what controllers and tests reference); `UnionGraphOrderService` accepts/returns
these same facade-nested types rather than duplicating them, and does not depend on
`UnionGraphService` itself (no circular bean dependency).

A small shared helper, `Boolean?.toSqlBooleanText()`, lives in `UnionGraphSupport.kt` in the same
package and is used by both `UnionGraphSnapshotBuilder` and `UnionGraphBatchProcessor`.

**Responsibilities** (as a whole, across the facade + collaborators):
- Creates union graph orders from multiple resource graphs
- Builds union graphs by combining resource graphs
- Handles incremental batch processing to prevent memory issues
- Manages union graph state (PENDING, PROCESSING, COMPLETED, FAILED)
- Supports resource filtering and expansion (e.g., expand distribution access services)
- Handles TTL-based automatic updates
- Manages resource snapshots for union graphs
- Merges catalog graph into snapshots when `includeCatalog = true`
- Filters legacy embedded catalog types from resource graph when `includeCatalog = false`

**Key Methods** (public facade methods on `UnionGraphService`, all thin delegates):
- `createOrder()` - Creates a new union graph order (→ `UnionGraphOrderService`)
- `processOrder()` - Processes a union graph order (full processing) (→ `UnionGraphBatchProcessor`)
- `processNextBatch()` - Processes next batch incrementally (→ `UnionGraphBatchProcessor`)
- `buildUnionGraph()` - Builds union graph snapshots from resources (→ `UnionGraphSnapshotBuilder`)
- `getOrder()` / `getAllOrders()` / `getAvailableOrders()` - Retrieves union graph order(s) (→ `UnionGraphOrderService`)
- `getResourceCount()` - Gets resource count for a union graph (→ `UnionGraphOrderService`)
- `resetOrderToPending()` - Resets union graph to pending state (→ `UnionGraphOrderService`)
- `updateOrder()` - Updates an existing union graph order (→ `UnionGraphOrderService`)
- `deleteOrder()` - Deletes union graph (→ `UnionGraphOrderService`)
- `lockOrderInNewTransaction()` / `getOrderInNewTransaction()` - Order locking helpers (→ `UnionGraphOrderService`)

Catalog merge/filter helpers (`mergeCatalogGraphIntoModel`, `filterCatalogFromModel`) live as private
methods on `UnionGraphSnapshotBuilder`, not on the facade.

**Union Graph Features**:
- **Resource Type Filtering**: Include/exclude specific resource types
- **Resource Filters**: Per-resource-type filters (e.g., `isOpenData`, `isRelatedToTransportportal`, `isDatasetSeries`)
- **Resource ID/URI Filtering**: Include specific resources by ID or URI
- **Distribution Expansion**: Automatically include DataService graphs referenced by datasets
- **Catalog Merging**: When `includeCatalog=true`, merges `catalog_graph_data` into snapshots; when false, excludes catalog metadata (with legacy filter fallback for old embedded data)
- **TTL Management**: Automatic updates based on time-to-live
- **Webhook Support**: Notifications on status changes

**Processing States**:
- `PENDING` - Order created, waiting for processing
- `PROCESSING` - Currently being built
- `COMPLETED` - Successfully built and ready
- `FAILED` - Processing failed

**Transaction Management**:
- The facade (`UnionGraphService`) itself carries no transaction annotations - all transaction
  boundaries live on the collaborators that actually do the work.
- `UnionGraphSnapshotBuilder.buildUnionGraph()` uses `REQUIRES_NEW` transaction propagation
- This ensures the method runs in a separate transaction from the caller
- **Important**: When testing methods that call `buildUnionGraph()`, ensure test data is committed before calling it
- Test methods should NOT use `@Transactional` annotation when calling `buildUnionGraph()` directly
- Use `transactionTemplate.execute {}` to commit test data before calling `buildUnionGraph()`

---

### 6. UnionGraphProcessor

**Location**: `src/main/kotlin/no/fdk/resourceservice/service/UnionGraphProcessor.kt`

**Purpose**: Background processor that schedules and manages union graph processing.

**Responsibilities**:
- Polls for pending union graph orders
- Processes orders asynchronously using thread pool
- Handles distributed locking to prevent duplicate processing
- Manages incremental batch processing for large graphs
- Cleans up stale locks from crashed instances
- Handles TTL expiration and automatic updates

**Scheduled Tasks**:
- `processPendingOrders()` - Runs every 5 seconds, processes pending orders
- `processIncrementalBatches()` - Runs every 10 seconds, processes one batch at a time
- `processExpiredOrders()` - Runs every hour, resets expired orders to PENDING
- `cleanupStaleLocks()` - Runs every 10 minutes, releases stale locks

**Key Methods**:
- `processPendingOrders()` - Finds and processes pending orders
- `processOrderAsync()` - Processes order asynchronously
- `processIncrementalBatches()` - Processes batches incrementally
- `processExpiredOrders()` - Handles TTL expiration
- `cleanupStaleLocks()` - Cleans up stale locks

**Distributed Processing**:
- Several instances can run at the same time without processing the same batch twice
- `UnionGraphOrderLock` (`UnionGraphOrderLock.kt`) holds a Postgres advisory lock per order while a build is
  started or a batch is processed. If the lock is taken, the instance skips the order until its next run.
  Postgres releases the lock if the instance crashes.
- All instances work on the oldest `PROCESSING` order, so more instances do not build graphs in parallel
- An order is claimed with an update that requires status `PENDING`, so only one instance can start a build.
  The same update clears `processing_state`, so a batch never sees the state of the previous build.
- These status changes also check the current status in the update itself:
  - Batches only complete or fail orders that are still `PROCESSING`
  - The TTL job only resets orders that are still `COMPLETED` and expired
  - The stale lock job only resets orders that are still `PROCESSING` and were claimed more than 48 hours ago
- Manual resets, and errors while starting a build, change the status without checking it
- `locked_by` and `locked_at` show which instance started the build and when. Any instance can process its batches.

---

### 7. WebhookService

**Location**: `src/main/kotlin/no/fdk/resourceservice/service/WebhookService.kt`

**Purpose**: Handles webhook notifications for union graph status changes.

**Responsibilities**:
- Calls webhook URLs asynchronously when union graph status changes
- Sends status change notifications with order details
- Handles connection errors gracefully
- Logs webhook call results

**Key Methods**:
- `callWebhook()` - Calls webhook URL asynchronously with status change payload

**Webhook Payload**:
```json
{
  "id": "order-id",
  "status": "COMPLETED",
  "previousStatus": "PROCESSING",
  "resourceTypes": ["DATASET", "CONCEPT"],
  "updateTtlHours": 24,
  "errorMessage": null,
  "createdAt": "2024-01-01T00:00:00Z",
  "updatedAt": "2024-01-01T01:00:00Z",
  "processedAt": "2024-01-01T01:00:00Z"
}
```

**Requirements**:
- Webhook URLs must use HTTPS
- Calls are asynchronous and non-blocking
- Failures are logged but don't affect order processing

---

## Agent Interaction Flow

### Event Processing Flow

```
Kafka Topic
    ↓
KafkaConsumer (extracts event)
    ↓
CircuitBreakerService (processes with circuit breaker)
    ↓
ResourceService (stores in database)
    ↓
PostgreSQL Database
```

### Union Graph Processing Flow

```
REST API Request
    ↓
UnionGraphController
    ↓
UnionGraphService (creates order)
    ↓
UnionGraphProcessor (scheduled task picks up order)
    ↓
UnionGraphService (processes order)
    ↓
ResourceService (retrieves resources)
    ↓
RdfService (converts formats)
    ↓
UnionGraphService (combines graphs)
    ↓
WebhookService (notifies on completion)
```

### Resource Retrieval Flow

```
REST API Request
    ↓
Controller (ConceptController, DatasetController, etc.)
    ↓
ResourceService (retrieves from database)
    ↓
RdfService (converts format if needed)
    ↓
HTTP Response (with content negotiation)
```

---

## Configuration

### Kafka Configuration
- Topics configured via `app.kafka.topics.*` properties
- Concurrency: 4 threads per topic
- Schema Registry for Avro serialization

### Circuit Breaker Configuration
- Separate circuit breakers per resource type
- Configurable failure thresholds and recovery settings
- See `CircuitBreakerConfig.kt` for details

### Union Graph Configuration
- Thread pool size: `UNION_GRAPH_MAX_POOL_SIZE`
- Batch size: Configurable per order
- Lock timeout: 48 hours
- See `UnionGraphConfig.kt` for details

---

## Monitoring and Metrics

### Metrics Exposed
- **Timers**: Processing duration for storage operations
- **Counters**: Error counts by type and resource type
- **Gauges**: Union graph order counts by status

### Health Checks
- Spring Boot Actuator endpoints
- Database connectivity checks
- Kafka consumer health

---

## Error Handling

### Event Processing Errors
- Invalid events: Acknowledged and skipped
- Processing failures: Nacked for retry
- Circuit breaker: Opens on repeated failures

### Union Graph Errors
- Processing failures: Order marked as FAILED
- Stale locks: Automatically cleaned up
- Memory issues: Handled via incremental batch processing

---

## Best Practices

1. **Timestamp Validation**: Always check timestamps before processing to avoid overwriting newer data
2. **Transaction Management**: Use appropriate transaction boundaries for data consistency
3. **Memory Management**: Use incremental processing for large union graphs
4. **Error Logging**: Log errors with sufficient context for debugging
5. **Metrics Collection**: Record metrics for all critical operations
6. **Circuit Breaker**: Use circuit breakers for external dependencies
7. **Distributed Locking**: Use database-level locking for distributed processing, and check the expected status in
   the update itself when changing the status of an order

---

## Transaction Management Considerations

### Testing Methods with REQUIRES_NEW Transactions

When testing methods that use `REQUIRES_NEW` transaction propagation (like `buildUnionGraph()`), special care must be taken:

**Problem**: 
- Methods annotated with `@Transactional(propagation = Propagation.REQUIRES_NEW)` start a new transaction
- This new transaction cannot see uncommitted data from the outer transaction
- If a test method is annotated with `@Transactional`, all test data remains uncommitted
- The `REQUIRES_NEW` method will not see the test data, causing failures

**Solution**:
1. **Remove `@Transactional` from test methods** that directly call methods with `REQUIRES_NEW`
2. **Use `transactionTemplate.execute {}`** to commit test data before calling the method
3. **Ensure data is committed** before invoking methods that use `REQUIRES_NEW`

**Example**:
```kotlin
@Test
fun `buildUnionGraph should process resources correctly`() {
    // Save resource in a transaction that commits
    transactionTemplate.execute {
        resourceRepository.save(resourceEntity)
        resourceRepository.flush()
    }
    
    // Ensure transaction is committed and resource is visible
    transactionTemplate.execute {
        resourceRepository.flush()
    }

    // Now buildUnionGraph (which uses REQUIRES_NEW) can see the committed data
    val result = unionGraphService.buildUnionGraph(
        listOf(ResourceType.DATASET),
        orderId = "test-order"
    )
    
    assertTrue(result)
}
```

**Methods Using REQUIRES_NEW**:
- These transaction annotations now live on the collaborators behind the `UnionGraphService` facade,
  not on the facade itself (the facade has no transaction annotations at all).
- `UnionGraphSnapshotBuilder.buildUnionGraph()` - Uses `REQUIRES_NEW` to ensure data consistency
- `UnionGraphBatchProcessor.processNextBatch()` - Uses `NOT_SUPPORTED` to run outside transactions
- `UnionGraphBatchProcessor.processOrder()` - Uses `NOT_SUPPORTED` to run outside transactions
- `UnionGraphBatchProcessor.initializeProcessingState()` - Uses `REQUIRES_NEW`
- `UnionGraphOrderService.lockOrderInNewTransaction()` / `getOrderInNewTransaction()` - Use `REQUIRES_NEW`
  so the PROCESSING status commits and is visible before/while `UnionGraphBatchProcessor` builds the graph
- `UnionGraphOrderLock.tryRun()` - Uses a `REQUIRES_NEW` transaction that only holds the advisory lock, and stays
  open while the action runs. This has some consequences:
  - The action must handle its own transactions, as `processOrder()` and `processNextBatch()` do. Otherwise its
    changes are not committed until the lock is released.
  - Do not replace it with a row lock (`FOR UPDATE`). The action updates the order on another connection and would
    wait for the row lock forever.
  - It uses one extra database connection, idle in a transaction. If `idle_in_transaction_session_timeout` is set in
    Postgres, it must be longer than the slowest batch.

**Why REQUIRES_NEW is Used**:
- Ensures that union graph building happens in a separate transaction
- Prevents long-running operations from holding locks on the main transaction
- Allows the main transaction to commit independently
- Ensures data visibility across different transaction boundaries

---

## Future Enhancements

Potential improvements for agents:
- Enhanced retry mechanisms with exponential backoff
- More granular circuit breaker configurations
- Additional metrics and monitoring
- Support for more RDF formats
- Enhanced webhook retry logic
- Streaming union graph processing for very large graphs
