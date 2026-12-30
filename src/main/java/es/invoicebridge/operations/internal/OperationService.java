package es.invoicebridge.operations.internal;

import es.invoicebridge.operations.api.OperationLog;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class OperationService implements OperationLog {
    private final OperationRepository repository;

    OperationService(OperationRepository repository) {
        this.repository = repository;
    }

    List<OperationView> list() {
        return repository.findAll().stream().map(OperationView::from).toList();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String actor, String action, long resourceId) {
        var entry = new Operation();
        entry.actor = actor;
        entry.action = action;
        entry.resourceId = resourceId;
        repository.save(entry);
    }
}
