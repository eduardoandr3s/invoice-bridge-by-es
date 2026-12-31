package es.invoicebridge.customers.internal;

import es.invoicebridge.companies.api.CompanyDirectory;
import es.invoicebridge.customers.api.CustomerDirectory;
import es.invoicebridge.operations.api.OperationLog;
import es.invoicebridge.security.api.CompanyAccess;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class CustomerService implements CustomerDirectory {
    private final CustomerRepository repository;
    private final CompanyAccess access;
    private final OperationLog operations;
    private final CompanyDirectory directory;

    CustomerService(CompanyAccess access, CustomerRepository repository, OperationLog operations, CompanyDirectory directory) {
        this.access = access;
        this.repository = repository;
        this.operations = operations;
        this.directory = directory;
    }

    List<CustomerView> list() {
        return repository.findByCompanyIdIn(access.companies()).stream().map(CustomerView::from).toList();
    }

    @Override
    public Optional<Reference> findReference(long id) {
        return repository.findByIdAndCompanyIdIn(id, access.companies()).map(customer -> new Reference(customer.id, customer.companyId));
    }

    @Transactional
    public CustomerView create(long companyId, String name, String email) {
        if (!directory.exists(companyId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        access.requireAdmin(companyId);
        var customer = new Customer();
        customer.companyId = companyId;
        customer.name = name.strip();
        customer.email = email;
        var saved = repository.save(customer);
        operations.record(companyId, "CREATE_CUSTOMER", saved.id);
        return CustomerView.from(saved);
    }
}
