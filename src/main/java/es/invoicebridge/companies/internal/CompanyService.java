package es.invoicebridge.companies.internal;

import es.invoicebridge.companies.api.CompanyDirectory;
import es.invoicebridge.operations.api.OperationLog;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CompanyService implements CompanyDirectory {
    private final CompanyRepository repository;
    private final OperationLog operations;

    CompanyService(CompanyRepository repository, OperationLog operations) {
        this.repository = repository;
        this.operations = operations;
    }

    List<CompanyView> list() {
        return repository.findAll().stream().map(CompanyView::from).toList();
    }

    @Override
    public boolean exists(long id) {
        return repository.existsById(id);
    }

    @Transactional
    public CompanyView create(String name, String actor) {
        var company = new Company();
        company.name = name.strip();
        var saved = repository.save(company);
        operations.record(actor, "CREATE_COMPANY", saved.id);
        return CompanyView.from(saved);
    }
}
