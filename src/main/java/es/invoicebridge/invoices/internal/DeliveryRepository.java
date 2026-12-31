package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.Provider;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

interface DeliveryRepository extends JpaRepository<Delivery, Long> {
    Optional<Delivery> findByActiveInvoiceId(long invoiceId);
    Optional<Delivery> findByInvoiceIdAndProvider(long invoiceId, Provider provider);
}
