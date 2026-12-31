package es.invoicebridge.invoices.internal;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Con workers a cero se aceptan envíos sin procesarlos. */
@ConfigurationProperties("bridge.delivery")
record DeliverySettings(Duration lease, List<Duration> retryDelays, int workers, Duration pollInterval) {
    static final int MAX_ATTEMPTS = 3;

    DeliverySettings {
        if (retryDelays.size() != MAX_ATTEMPTS - 1 || retryDelays.stream().anyMatch(Duration::isNegative)) {
            throw new IllegalArgumentException("bridge.delivery.retry-delays requiere dos esperas no negativas");
        }
        if (workers < 0 || workers > 32) {
            throw new IllegalArgumentException("bridge.delivery.workers debe estar entre 0 y 32");
        }
        if (!pollInterval.isPositive()) {
            throw new IllegalArgumentException("bridge.delivery.poll-interval debe ser positivo");
        }
        retryDelays = List.copyOf(retryDelays);
    }
}
