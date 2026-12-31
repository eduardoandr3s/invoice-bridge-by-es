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
    private final InvoiceLineRepository lineRepository;
    private final CompanyAccess access;
    private final OperationLog operations;
    private final CustomerDirectory directory;

    InvoiceService(CompanyAccess access, InvoiceRepository repository,
                   InvoiceLineRepository lineRepository, OperationLog operations, CustomerDirectory directory) {
        this.access = access;
        this.lineRepository = lineRepository;
        this.repository = repository;
        this.operations = operations;
        this.directory = directory;
    }

    List<InvoiceView> list() {
        return repository.findByCompanyIdIn(access.companies()).stream().map(InvoiceView::from).toList();
    }

    @Transactional(readOnly = true)
    public InvoiceDetail find(long id) {
        var invoice = repository.findByIdAndCompanyIdIn(id, access.companies())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var lines = lineRepository.findOrdered(invoice.id);
        return new InvoiceDetail(InvoiceView.from(invoice), lines.isEmpty() ? null : InvoiceCalculator.summarize(lines));
    }

    @Transactional
    public InvoiceView create(long customerId, String number, BigDecimal amount, List<InvoiceLineInput> lines) {
        var customer = directory.findReference(customerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        access.requireAdmin(customer.companyId());
        var invoice = new Invoice();
        invoice.companyId = customer.companyId();
        invoice.customerId = customer.id();
        invoice.number = number.strip();
        var breakdown = lines == null ? null : InvoiceCalculator.calculate(lines);
        invoice.amount = breakdown == null ? amount : breakdown.totals().amount();
        var saved = repository.save(invoice);
        if (breakdown != null) {
            lineRepository.save(saved.id, breakdown.lines());
        }
        operations.record(invoice.companyId, "CREATE_INVOICE", saved.id);
        return InvoiceView.from(saved);
    }
}
