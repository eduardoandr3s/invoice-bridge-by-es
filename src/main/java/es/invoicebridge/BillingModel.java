package es.invoicebridge;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;

@MappedSuperclass
abstract class Resource {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;
}

@Entity
class Company extends Resource {
    public String name;
}

@Entity
class Customer extends Resource {
    public Long companyId;
    public String name;
    public String email;
}

@Entity
@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"company_id", "number"}))
class Invoice extends Resource {
    @Column(name = "company_id")
    public Long companyId;
    public Long customerId;
    public String number;
    @Column(precision = 14, scale = 2)
    public BigDecimal amount;
    public Instant createdAt = Instant.now();
    public String status = "PENDING";
    public int attempts;
}

@Entity
class Operation extends Resource {
    public Instant createdAt = Instant.now();
    public String actor;
    public String action;
    public Long resourceId;

    protected Operation() {}

    Operation(String actor, String action, Long resourceId) {
        this.actor = actor;
        this.action = action;
        this.resourceId = resourceId;
    }
}
