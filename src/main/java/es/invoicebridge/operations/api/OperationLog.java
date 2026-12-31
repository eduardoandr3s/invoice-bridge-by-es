package es.invoicebridge.operations.api;

public interface OperationLog {
    /** Registra una acción del usuario autenticado. */
    void record(long companyId, String action, long resourceId);

    /** Registra en segundo plano una acción que el usuario indicado autorizó antes. */
    void record(long companyId, String actor, String action, long resourceId);
}
