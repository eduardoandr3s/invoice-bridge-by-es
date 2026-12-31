package es.invoicebridge.operations.internal;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
class Operation {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    Instant createdAt = Instant.now();
    Long companyId;
    String actor;
    String action;
    Long resourceId;

    protected Operation() {}
}
