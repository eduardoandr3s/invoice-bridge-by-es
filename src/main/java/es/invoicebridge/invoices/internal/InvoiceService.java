package es.invoicebridge.invoices.internal;

import es.invoicebridge.customers.api.CustomerDirectory;
import es.invoicebridge.operations.api.OperationLog;
import es.invoicebridge.security.api.CompanyAccess;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class InvoiceService {
    private final InvoiceRepository repository;
    private final CompanyAccess access;
    private final OperationLog operations;
    private final CustomerDirectory directory;

    InvoiceService(CompanyAccess access, InvoiceRepository repository, OperationLog operations, CustomerDirectory directory) {
        this.access = access;
        this.repository = repository;
        this.operations = operations;
        this.directory = directory;
    }

    List<InvoiceView> list() {
        return repository.findByCompanyIdIn(access.companies()).stream().map(InvoiceView::from).toList();
    }

    InvoiceView find(long id) {
        return repository.findByIdAndCompanyIdIn(id, access.companies()).map(InvoiceView::from)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional
    public InvoiceView create(long customerId, String number, BigDecimal amount) {
        var customer = directory.findReference(customerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        access.requireAdmin(customer.companyId());
        var invoice = new Invoice();
        invoice.companyId = customer.companyId();
        invoice.customerId = customer.id();
        invoice.number = number.strip();
        invoice.amount = amount;
        var saved = repository.save(invoice);
        operations.record(invoice.companyId, "CREATE_INVOICE", saved.id);
        return InvoiceView.from(saved);
    }
}
