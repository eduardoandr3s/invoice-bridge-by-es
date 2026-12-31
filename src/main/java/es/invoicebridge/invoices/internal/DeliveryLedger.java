package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.DeliveryRequest;
import es.invoicebridge.integrations.api.DeliveryResult;
import es.invoicebridge.integrations.api.Provider;
import es.invoicebridge.operations.api.OperationLog;
import es.invoicebridge.security.api.CompanyAccess;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.*;

/** Transacciones breves que rodean la llamada al proveedor. El bloqueo de la factura ordena las solicitudes. */
@Service
class DeliveryLedger {
    private final CompanyAccess access;
    private final InvoiceRepository invoices;
    private final DeliveryRepository deliveries;
    private final OperationLog operations;
    private final Duration lease;

    DeliveryLedger(CompanyAccess access, InvoiceRepository invoices, DeliveryRepository deliveries,
                   OperationLog operations, @Value("${bridge.delivery.lease}") Duration lease) {
        this.access = access;
        this.invoices = invoices;
        this.deliveries = deliveries;
        this.operations = operations;
        this.lease = lease;
    }

    record Reservation(long invoiceId, long deliveryId, int version, Provider provider, UUID key,
                       UUID invoiceReference, String number, BigDecimal amount) {
        DeliveryRequest attempt(int attempt) {
            return new DeliveryRequest(provider, attempt, key, invoiceReference, number, amount);
        }
    }

    Duration lease() {
        return lease;
    }

    @Transactional
    public Reservation reserve(long id, Provider provider, String gateway) {
        var invoice = lock(id);
        if ("SENT".equals(invoice.status)) {
            throw new ResponseStatusException(CONFLICT, "Factura ya enviada");
        }
        var now = Instant.now();
        deliveries.findByActiveInvoiceId(id).ifPresent(active -> {
            if (active.isReserved(now)) {
                throw new ResponseStatusException(CONFLICT, "Envío en curso");
            }
            if (active.provider != provider || !active.gateway.equals(gateway)) {
                throw new ResponseStatusException(CONFLICT, "Envío pendiente de conciliar con " + active.provider
                        + " en modo " + active.gateway);
            }
        });
        var delivery = deliveries.findByInvoiceIdAndProvider(id, provider)
                .orElseGet(() -> new Delivery(id, provider));
        delivery.reserve(gateway, now.plus(lease));
        delivery = deliveries.save(delivery);
        return new Reservation(id, delivery.id, delivery.reservation, provider, delivery.idempotencyKey,
                delivery.invoiceReference, invoice.number, invoice.amount);
    }

    /** Registra un intento. Solo el último cambia el estado de la factura y libera la reserva. */
    @Transactional
    public InvoiceView record(Reservation reservation, DeliveryResult result, boolean last) {
        var invoice = lock(reservation.invoiceId());
        var delivery = deliveries.findById(reservation.deliveryId()).orElseThrow();
        if (!delivery.isActive() || delivery.reservation != reservation.version()) {
            throw new ResponseStatusException(CONFLICT, "La reserva del envío ha caducado. Consulta la factura.");
        }
        invoice.attempts++;
        operations.record(invoice.companyId, "SEND_" + reservation.provider() + "_" + result.status(), invoice.id);
        if (result.status() == DeliveryResult.Status.UNCERTAIN) {
            delivery.uncertain = true;
        }
        if (result.status() == DeliveryResult.Status.SENT) {
            delivery.accept(result.receiptId());
            invoice.status = "SENT";
        } else if (last) {
            delivery.fail();
            invoice.status = "FAILED";
        } else {
            delivery.leaseUntil = Instant.now().plus(lease);
        }
        return InvoiceView.from(invoice);
    }

    private Invoice lock(long id) {
        return invoices.findForSendingByIdAndCompanyIdIn(id, access.administered())
                .orElseThrow(() -> new ResponseStatusException(
                        invoices.existsByIdAndCompanyIdIn(id, access.companies()) ? FORBIDDEN : NOT_FOUND));
    }
}
