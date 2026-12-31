package es.invoicebridge.operations.internal;

import java.util.List;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaRepository;

interface OperationRepository extends JpaRepository<Operation, Long> {
    List<Operation> findByCompanyIdIn(Set<Long> companies);
}
