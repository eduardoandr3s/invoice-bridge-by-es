package es.invoicebridge.integrations.internal;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.DeliveryRequest;
import es.invoicebridge.integrations.api.DeliveryResult;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "bridge.delivery.mode", havingValue = "local")
class SimulatedGateway implements DeliveryGateway {
    @Override
    public String mode() {
        return "LOCAL";
    }

    @Override
    public Duration timeout() {
        return Duration.ZERO;
    }

    @Override
    public DeliveryResult deliver(DeliveryRequest request) {
        boolean accepted = switch (request.provider()) {
            case SUCCESS -> true;
            case FAIL -> false;
            case RECOVER -> request.attempt() >= 2;
        };
        return accepted ? DeliveryResult.accepted("local-" + request.key()) : DeliveryResult.unavailable();
    }
}
