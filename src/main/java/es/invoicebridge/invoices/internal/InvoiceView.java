package es.invoicebridge.invoices.internal;

import java.math.BigDecimal;
import java.time.Instant;

record InvoiceView(Long id, Long companyId, Long customerId, String number, BigDecimal amount,
                   Instant createdAt, String status, int attempts) {
    static InvoiceView from(Invoice invoice) {
        return new InvoiceView(invoice.id, invoice.companyId, invoice.customerId, invoice.number,
                invoice.amount, invoice.createdAt, invoice.status, invoice.attempts);
    }
}
