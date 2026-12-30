package es.invoicebridge.integrations.internal;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.Provider;
import org.springframework.stereotype.Component;

@Component
class SimulatedGateway implements DeliveryGateway {
    @Override
    public boolean deliver(Provider provider, int attempt) {
        return switch (provider) {
            case SUCCESS -> true;
            case FAIL -> false;
            case RECOVER -> attempt >= 2;
        };
    }
}
