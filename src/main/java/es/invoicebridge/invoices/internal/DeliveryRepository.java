package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.Provider;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;

interface DeliveryRepository extends JpaRepository<Delivery, Long> {
    String SKIP_LOCKED = "-2";

    Optional<Delivery> findByActiveInvoiceId(long invoiceId);
    Optional<Delivery> findByInvoiceIdAndProvider(long invoiceId, Provider provider);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Delivery> findForRecordingById(long id);

    /** Bloquea las entregas vencidas de una empresa y omite las que otro trabajador tiene bloqueadas. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = SKIP_LOCKED))
    @Query("""
            select d from Delivery d
            where d.provider = :provider and d.gateway = :gateway and d.companyId = :companyId
              and d.nextRunAt <= :now and (d.leaseUntil is null or d.leaseUntil <= :now)
            order by d.nextRunAt, d.id
            """)
    List<Delivery> findDue(Provider provider, String gateway, long companyId, Instant now, Limit limit);
}
