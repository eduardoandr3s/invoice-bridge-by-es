package es.invoicebridge.integrations.api;

import java.math.BigDecimal;
import java.util.UUID;

/** Un intento de entrega. La clave y el contenido se repiten en todos los intentos de la misma entrega. */
public record DeliveryRequest(Provider provider, int attempt, UUID key, UUID invoiceReference,
                              String number, BigDecimal amount) {}
