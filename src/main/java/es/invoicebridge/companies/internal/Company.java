package es.invoicebridge.companies.internal;

import jakarta.persistence.*;

@Entity
class Company {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    String name;

    protected Company() {}
}
