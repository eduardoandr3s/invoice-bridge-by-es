package es.invoicebridge.operations.api;

public interface OperationLog {
    void record(String actor, String action, long resourceId);
}
