package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.Provider;
import org.springframework.stereotype.Service;

/** Coordina hasta tres intentos sin mantener una transacción abierta durante la llamada al proveedor. */
@Service
class DeliveryService {
    private static final int MAX_ATTEMPTS = 3;

    private final DeliveryLedger ledger;
    private final DeliveryGateway gateway;

    DeliveryService(DeliveryLedger ledger, DeliveryGateway gateway) {
        if (ledger.lease().compareTo(gateway.timeout()) <= 0) {
            throw new IllegalStateException("bridge.delivery.lease debe superar el plazo de un intento");
        }
        this.ledger = ledger;
        this.gateway = gateway;
    }

    InvoiceView send(long id, Provider provider) {
        var reservation = ledger.reserve(id, provider, gateway.mode());
        for (int attempt = 1; ; attempt++) {
            var result = gateway.deliver(reservation.attempt(attempt));
            boolean last = !result.retryable() || attempt == MAX_ATTEMPTS;
            var invoice = ledger.record(reservation, result, last);
            if (last) {
                return invoice;
            }
        }
    }
}
