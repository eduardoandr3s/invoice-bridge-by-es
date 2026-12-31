package es.invoicebridge.customers.internal;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaRepository;

interface CustomerRepository extends JpaRepository<Customer, Long> {
    List<Customer> findByCompanyIdIn(Set<Long> companies);
    Optional<Customer> findByIdAndCompanyIdIn(long id, Set<Long> companies);
}
