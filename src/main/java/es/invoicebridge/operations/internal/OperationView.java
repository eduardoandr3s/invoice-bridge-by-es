package es.invoicebridge.operations.internal;

import java.time.Instant;

record OperationView(Long id, Instant createdAt, String actor, String action, Long resourceId) {
    static OperationView from(Operation operation) {
        return new OperationView(operation.id, operation.createdAt, operation.actor, operation.action, operation.resourceId);
    }
}
