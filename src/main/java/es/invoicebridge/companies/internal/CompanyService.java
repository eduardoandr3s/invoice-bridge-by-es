package es.invoicebridge.companies.internal;

import es.invoicebridge.companies.api.CompanyDirectory;
import es.invoicebridge.operations.api.OperationLog;
import es.invoicebridge.security.api.CompanyAccess;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CompanyService implements CompanyDirectory {
    private final CompanyRepository repository;
    private final CompanyAccess access;
    private final OperationLog operations;

    CompanyService(CompanyAccess access, CompanyRepository repository, OperationLog operations) {
        this.access = access;
        this.repository = repository;
        this.operations = operations;
    }

    List<CompanyView> list() {
        return repository.findAllById(access.companies()).stream().map(CompanyView::from).toList();
    }

    @Override
    public boolean exists(long id) {
        return access.companies().contains(id) && repository.existsById(id);
    }

    @Transactional
    public CompanyView create(String name) {
        access.requirePlatformAdmin();
        var company = new Company();
        company.name = name.strip();
        var saved = repository.save(company);
        operations.record(saved.id, "CREATE_COMPANY", saved.id);
        return CompanyView.from(saved);
    }
}
