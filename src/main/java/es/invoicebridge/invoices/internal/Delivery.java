package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.Provider;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** Entrega de una factura a un proveedor. Conserva su clave entre reintentos y recuperaciones. */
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
    int reservation;
    Instant leaseUntil;
    String receiptId;
    Instant createdAt = Instant.now();

    protected Delivery() {}

    Delivery(long invoiceId, Provider provider) {
        this.invoiceId = invoiceId;
        this.provider = provider;
    }

    boolean isActive() {
        return activeInvoiceId != null;
    }

    boolean isReserved(Instant now) {
        return leaseUntil != null && leaseUntil.isAfter(now);
    }

    void reserve(String gateway, Instant until) {
        // Quien tenía la reserva vencida pudo llamar al proveedor sin llegar a registrar el resultado.
        uncertain = isActive();
        this.gateway = gateway;
        status = "ACTIVE";
        activeInvoiceId = invoiceId;
        reservation++;
        leaseUntil = until;
    }

    void accept(String receiptId) {
        close("SENT");
        uncertain = false;
        this.receiptId = receiptId;
    }

    /** Libera la reserva. Una entrega incierta sigue activa hasta conciliarla con el mismo proveedor. */
    void fail() {
        if (uncertain) {
            leaseUntil = null;
        } else {
            close("FAILED");
        }
    }

    private void close(String status) {
        this.status = status;
        activeInvoiceId = null;
        leaseUntil = null;
    }
}
