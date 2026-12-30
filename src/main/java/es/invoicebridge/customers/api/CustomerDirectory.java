package es.invoicebridge.customers.api;

import java.util.Optional;

public interface CustomerDirectory {
    record Reference(long id, long companyId) {}

    Optional<Reference> findReference(long id);
}
