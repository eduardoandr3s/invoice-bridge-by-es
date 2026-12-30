package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.Provider;
import es.invoicebridge.operations.api.OperationLog;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeliveryServiceTest {
    @Test
    void stopsOnRecoveryAndRejectsDuplicateDelivery() {
        var invoices = mock(InvoiceRepository.class);
        var operations = mock(OperationLog.class);
        var gateway = mock(DeliveryGateway.class);
        var delivery = new DeliveryService(invoices, operations, gateway);
        var invoice = new Invoice();
        when(invoices.findForSendingById(1L)).thenReturn(Optional.of(invoice));
        when(gateway.deliver(Provider.RECOVER, 2)).thenReturn(true);

        var result = delivery.send(1, Provider.RECOVER, "admin");
        assertEquals(2, result.attempts());
        assertEquals("SENT", result.status());
        var error = assertThrows(ResponseStatusException.class,
                () -> delivery.send(1, Provider.SUCCESS, "admin"));
        assertEquals(409, error.getStatusCode().value());
        verify(gateway).deliver(Provider.RECOVER, 1);
        verify(gateway).deliver(Provider.RECOVER, 2);
        verify(operations).record("admin", "SEND_RECOVER_FAILED", 1L);
        verify(operations).record("admin", "SEND_RECOVER_SENT", 1L);
        verifyNoMoreInteractions(gateway, operations);
    }
}
