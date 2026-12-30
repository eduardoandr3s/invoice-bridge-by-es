package es.invoicebridge.invoices.internal;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"company_id", "number"}))
class Invoice {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @Column(name = "company_id")
    Long companyId;
    Long customerId;
    String number;
    @Column(precision = 14, scale = 2)
    BigDecimal amount;
    Instant createdAt = Instant.now();
    String status = "PENDING";
    int attempts;

    protected Invoice() {}
}
