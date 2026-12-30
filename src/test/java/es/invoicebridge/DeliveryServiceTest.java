package es.invoicebridge;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeliveryServiceTest {
    @Test
    void stopsOnRecoveryAndRejectsDuplicateDelivery() {
        var invoices = mock(Invoices.class);
        var operations = mock(Operations.class);
        var delivery = new DeliveryService(invoices, operations);
        var invoice = new Invoice();
        when(invoices.findForSendingById(1L)).thenReturn(Optional.of(invoice));

        delivery.send(1, Provider.RECOVER, "admin");
        assertEquals(2, invoice.attempts);
        assertEquals("SENT", invoice.status);
        var error = assertThrows(ResponseStatusException.class,
                () -> delivery.send(1, Provider.SUCCESS, "admin"));
        assertEquals(409, error.getStatusCode().value());
        verify(operations, times(2)).save(any(Operation.class));
    }
}
