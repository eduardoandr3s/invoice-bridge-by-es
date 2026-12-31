package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.Provider;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** Entrega de una factura a un proveedor. Conserva su clave entre solicitudes, reintentos y recuperaciones. */
@Entity
class Delivery {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    Long invoiceId;
    Long activeInvoiceId;
    @Enumerated(EnumType.STRING)
    @Column(columnDefinition = "varchar(20)")
    Provider provider;
    String gateway;
    UUID idempotencyKey = UUID.randomUUID();
    UUID invoiceReference = UUID.randomUUID();
    String status;
    boolean uncertain;
    int reservation = 1;
    Instant leaseUntil;
    String receiptId;
    Instant createdAt;
    Long companyId;
    String actor;
    int attempt;
    Instant nextRunAt;

    protected Delivery() {}

    Delivery(long invoiceId, Provider provider, Instant createdAt) {
        this.invoiceId = invoiceId;
        this.provider = provider;
        this.createdAt = createdAt;
    }

    boolean isActive() {
        return activeInvoiceId != null;
    }

    boolean isQueued() {
        return nextRunAt != null;
    }

    boolean isReserved(Instant now) {
        return leaseUntil != null && leaseUntil.isAfter(now);
    }

    boolean isHeldBy(int reservation) {
        return isQueued() && leaseUntil != null && this.reservation == reservation;
    }

    void enqueue(String gateway, long companyId, String actor, Instant now) {
        // Una entrega activa pudo aceptarse en una solicitud anterior sin que conste su recibo.
        uncertain = isActive();
        this.gateway = gateway;
        this.companyId = companyId;
        this.actor = actor;
        status = "ACTIVE";
        activeInvoiceId = invoiceId;
        attempt = 1;
        leaseUntil = null;
        nextRunAt = now;
    }

    void reserve(Instant until) {
        // Quien tenía la reserva vencida pudo llamar al proveedor sin llegar a registrar el resultado.
        uncertain |= leaseUntil != null;
        reservation++;
        leaseUntil = until;
    }

    void retry(Instant at) {
        attempt++;
        leaseUntil = null;
        nextRunAt = at;
    }

    void accept(String receiptId) {
        close("SENT");
        uncertain = false;
        this.receiptId = receiptId;
    }

    /** Termina la solicitud. Una entrega incierta sigue activa hasta conciliarla con el mismo proveedor. */
    void fail() {
        if (uncertain) {
            leaseUntil = null;
            nextRunAt = null;
        } else {
            close("FAILED");
        }
    }

    private void close(String status) {
        this.status = status;
        activeInvoiceId = null;
        leaseUntil = null;
        nextRunAt = null;
    }
}
