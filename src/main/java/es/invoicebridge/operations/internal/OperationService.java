package es.invoicebridge.operations.internal;

import es.invoicebridge.operations.api.OperationLog;
import es.invoicebridge.security.api.CompanyAccess;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class OperationService implements OperationLog {
    private final CompanyAccess access;
    private final OperationRepository repository;

    OperationService(CompanyAccess access, OperationRepository repository) {
        this.access = access;
        this.repository = repository;
    }

    List<OperationView> list() {
        return repository.findByCompanyIdIn(access.companies()).stream().map(OperationView::from).toList();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(long companyId, String action, long resourceId) {
        record(companyId, access.subject(), action, resourceId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(long companyId, String actor, String action, long resourceId) {
        var entry = new Operation();
        entry.actor = actor;
        entry.companyId = companyId;
        entry.action = action;
        entry.resourceId = resourceId;
        repository.save(entry);
    }
}
