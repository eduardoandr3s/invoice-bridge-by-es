package es.invoicebridge.integrations.api;

public record DeliveryResult(Status status, boolean retryable, String receiptId) {
    public enum Status {
        SENT, FAILED,
        /** El proveedor pudo aceptar la entrega, pero no hay un recibo que lo confirme. */
        UNCERTAIN
    }

    public static DeliveryResult accepted(String receiptId) {
        return new DeliveryResult(Status.SENT, false, receiptId);
    }

    public static DeliveryResult unavailable() {
        return new DeliveryResult(Status.FAILED, true, null);
    }

    public static DeliveryResult rejected() {
        return new DeliveryResult(Status.FAILED, false, null);
    }

    public static DeliveryResult noResponse() {
        return new DeliveryResult(Status.UNCERTAIN, true, null);
    }

    public static DeliveryResult unreadable() {
        return new DeliveryResult(Status.UNCERTAIN, false, null);
    }
}
