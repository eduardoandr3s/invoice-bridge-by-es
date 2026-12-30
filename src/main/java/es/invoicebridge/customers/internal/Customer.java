package es.invoicebridge.customers.internal;

import jakarta.persistence.*;

@Entity
class Customer {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    Long companyId;
    String name;
    String email;

    protected Customer() {}
}
