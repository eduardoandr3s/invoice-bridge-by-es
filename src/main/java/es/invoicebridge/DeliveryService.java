package es.invoicebridge;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

enum Provider {
    SUCCESS, FAIL, RECOVER;

    boolean deliver(Invoice invoice, int attempt) {
        return switch (this) {
            case SUCCESS -> true;
            case FAIL -> false;
            case RECOVER -> attempt >= 2;
        };
    }
}

@Service
class DeliveryService {
    private final Invoices invoices;
    private final Operations operations;

    DeliveryService(Invoices invoices, Operations operations) {
        this.invoices = invoices;
        this.operations = operations;
    }

    @Transactional
    public Invoice send(long id, Provider provider, String actor) {
        var invoice = invoices.findForSendingById(id)
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        if ("SENT".equals(invoice.status)) {
            throw new ResponseStatusException(CONFLICT, "Factura ya enviada");
        }
        for (int attempt = 1; attempt <= 3; attempt++) {
            invoice.attempts++;
            boolean sent = provider.deliver(invoice, attempt);
            invoice.status = sent ? "SENT" : "FAILED";
            operations.save(new Operation(actor,
                    "SEND_" + provider + "_" + invoice.status, id));
            if (sent) break;
        }
        return invoice;
    }
}
