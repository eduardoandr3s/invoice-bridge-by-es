package es.invoicebridge.customers.internal;

import es.invoicebridge.companies.api.CompanyDirectory;
import es.invoicebridge.customers.api.CustomerDirectory;
import es.invoicebridge.operations.api.OperationLog;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class CustomerService implements CustomerDirectory {
    private final CustomerRepository repository;
    private final OperationLog operations;
    private final CompanyDirectory directory;

    CustomerService(CustomerRepository repository, OperationLog operations, CompanyDirectory directory) {
        this.repository = repository;
        this.operations = operations;
        this.directory = directory;
    }

    List<CustomerView> list() {
        return repository.findAll().stream().map(CustomerView::from).toList();
    }

    @Override
    public Optional<Reference> findReference(long id) {
        return repository.findById(id).map(customer -> new Reference(customer.id, customer.companyId));
    }

    @Transactional
    public CustomerView create(long companyId, String name, String email, String actor) {
        if (!directory.exists(companyId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var customer = new Customer();
        customer.companyId = companyId;
        customer.name = name.strip();
        customer.email = email;
        var saved = repository.save(customer);
        operations.record(actor, "CREATE_CUSTOMER", saved.id);
        return CustomerView.from(saved);
    }
}
