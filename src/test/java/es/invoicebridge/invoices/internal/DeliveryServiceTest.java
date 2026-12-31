package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.DeliveryRequest;
import es.invoicebridge.integrations.api.DeliveryResult;
import es.invoicebridge.integrations.api.Provider;
import es.invoicebridge.operations.api.OperationLog;
import es.invoicebridge.security.api.CompanyAccess;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class DeliveryServiceTest {
    private static final Duration LEASE = Duration.ofSeconds(30);

    private final InvoiceRepository invoices = mock(InvoiceRepository.class);
    private final DeliveryRepository deliveries = mock(DeliveryRepository.class);
    private final OperationLog operations = mock(OperationLog.class);
    private final DeliveryGateway gateway = mock(DeliveryGateway.class);
    private final Invoice invoice = new Invoice();
    private Delivery stored;

    @BeforeEach
    void storeOneInvoiceAndItsDelivery() {
        invoice.id = 1L;
        invoice.companyId = 2L;
        when(invoices.findForSendingByIdAndCompanyIdIn(1L, Set.of(2L))).thenReturn(Optional.of(invoice));
        when(deliveries.save(any())).thenAnswer(call -> {
            stored = call.getArgument(0);
            stored.id = 3L;
            return stored;
        });
        when(deliveries.findById(3L)).thenAnswer(call -> Optional.ofNullable(stored));
        when(deliveries.findByInvoiceIdAndProvider(eq(1L), any())).thenAnswer(call -> Optional.ofNullable(stored)
                .filter(delivery -> delivery.provider == call.getArgument(1)));
        when(deliveries.findByActiveInvoiceId(1L))
                .thenAnswer(call -> Optional.ofNullable(stored).filter(Delivery::isActive));
        when(gateway.mode()).thenReturn("HTTP");
        when(gateway.timeout()).thenReturn(LEASE.minusMillis(1));
    }

    @Test
    void stopsOnRecoveryAndRejectsDuplicateDelivery() {
        when(gateway.deliver(any())).thenReturn(DeliveryResult.unavailable(), DeliveryResult.accepted("r-1"));
        var delivery = service();

        var result = delivery.send(1, Provider.RECOVER);
        assertEquals(2, result.attempts());
        assertEquals("SENT", result.status());
        var error = assertThrows(ResponseStatusException.class,
                () -> delivery.send(1, Provider.SUCCESS));
        assertEquals(409, error.getStatusCode().value());

        var attempts = ArgumentCaptor.forClass(DeliveryRequest.class);
        verify(gateway, times(2)).deliver(attempts.capture());
        var first = attempts.getAllValues().getFirst();
        assertEquals(new DeliveryRequest(Provider.RECOVER, 1, stored.idempotencyKey, stored.invoiceReference,
                invoice.number, invoice.amount), first);
        assertEquals(new DeliveryRequest(Provider.RECOVER, 2, first.key(), first.invoiceReference(),
                first.number(), first.amount()), attempts.getAllValues().getLast());
        verify(operations).record(2L, "SEND_RECOVER_FAILED", 1L);
        verify(operations).record(2L, "SEND_RECOVER_SENT", 1L);
        verifyNoMoreInteractions(operations);
    }

    @Test
    void givesUpAfterThreeTransientAttemptsWithoutTouchingTheInvoiceBefore() {
        when(gateway.deliver(any())).thenAnswer(call -> {
            assertEquals("PENDING", invoice.status);
            assertTrue(stored.isReserved(Instant.now()));
            return DeliveryResult.unavailable();
        });
        var result = service().send(1, Provider.FAIL);
        assertEquals(3, result.attempts());
        assertEquals("FAILED", result.status());
        verify(gateway, times(3)).deliver(any());
        verify(operations, times(3)).record(2L, "SEND_FAIL_FAILED", 1L);
        assertFalse(stored.isActive());
    }

    @Test
    void stopsAfterTheFirstDefinitiveResult() {
        when(gateway.deliver(any())).thenReturn(DeliveryResult.rejected());
        assertEquals("FAILED", service().send(1, Provider.SUCCESS).status());
        assertEquals(1, invoice.attempts);
        assertFalse(stored.isActive());

        stored = null;
        when(gateway.deliver(any())).thenReturn(DeliveryResult.unreadable());
        assertEquals("FAILED", service().send(1, Provider.SUCCESS).status());
        assertEquals(2, invoice.attempts);
        assertTrue(stored.isActive() && stored.uncertain);
        verify(gateway, times(2)).deliver(any());
        verify(operations).record(2L, "SEND_SUCCESS_FAILED", 1L);
        verify(operations).record(2L, "SEND_SUCCESS_UNCERTAIN", 1L);
    }

    @Test
    void refusesAnotherReservationUntilTheLeaseExpires() {
        var ledger = ledger();
        var first = ledger.reserve(1, Provider.SUCCESS, "HTTP");
        assertConflict(() -> ledger.reserve(1, Provider.SUCCESS, "HTTP"));

        stored.leaseUntil = Instant.now().minusMillis(1);
        var second = ledger.reserve(1, Provider.SUCCESS, "HTTP");
        assertEquals(first.key(), second.key());
        assertEquals(first.invoiceReference(), second.invoiceReference());
        assertTrue(stored.uncertain);

        // Solo la última reserva puede registrar resultados, incluso si la primera obtuvo el recibo.
        assertConflict(() -> ledger.record(first, DeliveryResult.accepted("r-1"), true));
        assertEquals(0, invoice.attempts);
        assertEquals("PENDING", invoice.status);
        verify(operations, never()).record(anyLong(), anyString(), anyLong());
        assertEquals("SENT", ledger.record(second, DeliveryResult.accepted("r-1"), true).status());
        assertConflict(() -> ledger.record(second, DeliveryResult.rejected(), true));
    }

    @Test
    void requiresALeaseLongerThanOneAttempt() {
        when(gateway.timeout()).thenReturn(LEASE);
        assertThrows(IllegalStateException.class, this::service);
        when(gateway.timeout()).thenReturn(LEASE.plusMillis(1));
        assertThrows(IllegalStateException.class, this::service);
    }

    private static void assertConflict(Executable action) {
        assertEquals(409, assertThrows(ResponseStatusException.class, action).getStatusCode().value());
    }

    private DeliveryService service() {
        return new DeliveryService(ledger(), gateway);
    }

    private DeliveryLedger ledger() {
        var access = mock(CompanyAccess.class);
        when(access.administered()).thenReturn(Set.of(2L));
        return new DeliveryLedger(access, invoices, deliveries, operations, LEASE);
    }
}
