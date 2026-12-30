package es.invoicebridge.integrations.internal;

import es.invoicebridge.integrations.api.Provider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SimulatedGatewayTest {
    @Test
    void simulatesEachProviderByAttemptWithinTheRequest() {
        var gateway = new SimulatedGateway();
        assertTrue(gateway.deliver(Provider.SUCCESS, 1));
        assertFalse(gateway.deliver(Provider.FAIL, 3));
        assertFalse(gateway.deliver(Provider.RECOVER, 1));
        assertTrue(gateway.deliver(Provider.RECOVER, 2));
    }
}
