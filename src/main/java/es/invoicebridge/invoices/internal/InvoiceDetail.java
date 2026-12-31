package es.invoicebridge.invoices.internal;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

record InvoiceDetail(@JsonUnwrapped InvoiceView invoice, @JsonUnwrapped InvoiceCalculator.Breakdown breakdown) {}
