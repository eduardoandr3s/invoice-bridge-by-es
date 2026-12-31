package es.invoicebridge.invoices.internal;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

interface InvoiceRepository extends JpaRepository<Invoice, Long> {
    List<Invoice> findByCompanyIdIn(Set<Long> companies);
    Optional<Invoice> findByIdAndCompanyIdIn(long id, Set<Long> companies);
    boolean existsByIdAndCompanyIdIn(long id, Set<Long> companies);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Invoice> findForSendingByIdAndCompanyIdIn(long id, Set<Long> companies);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Invoice> findForDeliveryByIdAndCompanyId(long id, long companyId);
}
