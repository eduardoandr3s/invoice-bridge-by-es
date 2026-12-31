package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.Provider;
import es.invoicebridge.operations.api.OperationLog;
import java.util.Optional;
import java.util.Set;
import es.invoicebridge.security.api.CompanyAccess;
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
        var access = mock(CompanyAccess.class);
        when(access.administered()).thenReturn(Set.of(2L));
        var delivery = new DeliveryService(access, invoices, operations, gateway);
        var invoice = new Invoice();
        invoice.companyId = 2L;
        when(invoices.findForSendingByIdAndCompanyIdIn(1L, Set.of(2L))).thenReturn(Optional.of(invoice));
        when(gateway.deliver(Provider.RECOVER, 2)).thenReturn(true);

        var result = delivery.send(1, Provider.RECOVER);
        assertEquals(2, result.attempts());
        assertEquals("SENT", result.status());
        var error = assertThrows(ResponseStatusException.class,
                () -> delivery.send(1, Provider.SUCCESS));
        assertEquals(409, error.getStatusCode().value());
        verify(gateway).deliver(Provider.RECOVER, 1);
        verify(gateway).deliver(Provider.RECOVER, 2);
        verify(operations).record(2L, "SEND_RECOVER_FAILED", 1L);
        verify(operations).record(2L, "SEND_RECOVER_SENT", 1L);
        verifyNoMoreInteractions(gateway, operations);
    }
}
