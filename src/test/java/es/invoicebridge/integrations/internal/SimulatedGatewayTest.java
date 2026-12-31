package es.invoicebridge.integrations.internal;

import es.invoicebridge.integrations.api.DeliveryRequest;
import es.invoicebridge.integrations.api.DeliveryResult;
import es.invoicebridge.integrations.api.Provider;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SimulatedGatewayTest {
    private final SimulatedGateway gateway = new SimulatedGateway();
    private final UUID key = UUID.randomUUID();

    @Test
    void simulatesEachProviderByAttemptWithinTheRequest() {
        var accepted = DeliveryResult.accepted("local-" + key);
        assertEquals(accepted, deliver(Provider.SUCCESS, 1));
        assertEquals(DeliveryResult.unavailable(), deliver(Provider.FAIL, 3));
        assertEquals(DeliveryResult.unavailable(), deliver(Provider.RECOVER, 1));
        assertEquals(accepted, deliver(Provider.RECOVER, 2));
        assertEquals("LOCAL", gateway.mode());
    }

    private DeliveryResult deliver(Provider provider, int attempt) {
        return gateway.deliver(new DeliveryRequest(provider, attempt, key, UUID.randomUUID(), "F-1", BigDecimal.ONE));
    }
}
