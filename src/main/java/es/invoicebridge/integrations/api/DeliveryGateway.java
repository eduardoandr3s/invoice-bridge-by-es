package es.invoicebridge.integrations.api;

public interface DeliveryGateway {
    boolean deliver(Provider provider, int attempt);
}
