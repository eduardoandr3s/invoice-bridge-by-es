package es.invoicebridge.operations.api;

public interface OperationLog {
    void record(long companyId, String action, long resourceId);
}
