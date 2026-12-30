package es.invoicebridge;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

interface Companies extends JpaRepository<Company, Long> {}
interface Customers extends JpaRepository<Customer, Long> {}
interface Operations extends JpaRepository<Operation, Long> {}
interface Invoices extends JpaRepository<Invoice, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Invoice> findForSendingById(Long id);
}
