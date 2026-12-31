package es.invoicebridge.integrations.api;

import java.time.Duration;

public interface DeliveryGateway {
    /** Identifica el entorno de entrega. Una entrega sin conciliar solo puede continuar en el mismo modo. */
    String mode();

    /** Plazo máximo de un intento. */
    Duration timeout();

    /** Realiza una sola llamada al proveedor, sin reintentos. */
    DeliveryResult deliver(DeliveryRequest request);
}
