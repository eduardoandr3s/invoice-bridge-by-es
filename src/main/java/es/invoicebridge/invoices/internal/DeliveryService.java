package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.Provider;
import es.invoicebridge.operations.api.OperationLog;
import es.invoicebridge.security.api.CompanyAccess;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.*;

@Service
class DeliveryService {
    private final InvoiceRepository invoices;
    private final CompanyAccess access;
    private final OperationLog operations;
    private final DeliveryGateway gateway;

    DeliveryService(CompanyAccess access, InvoiceRepository invoices, OperationLog operations, DeliveryGateway gateway) {
        this.access = access;
        this.invoices = invoices;
        this.operations = operations;
        this.gateway = gateway;
    }

    @Transactional
    public InvoiceView send(long id, Provider provider) {
        var invoice = invoices.findForSendingByIdAndCompanyIdIn(id, access.administered())
                .orElseThrow(() -> new ResponseStatusException(
                        invoices.existsByIdAndCompanyIdIn(id, access.companies()) ? FORBIDDEN : NOT_FOUND));
        if ("SENT".equals(invoice.status)) {
            throw new ResponseStatusException(CONFLICT, "Factura ya enviada");
        }
        for (int attempt = 1; attempt <= 3; attempt++) {
            invoice.attempts++;
            boolean sent = gateway.deliver(provider, attempt);
            invoice.status = sent ? "SENT" : "FAILED";
            operations.record(invoice.companyId, "SEND_" + provider + "_" + invoice.status, id);
            if (sent) break;
        }
        return InvoiceView.from(invoice);
    }
}
