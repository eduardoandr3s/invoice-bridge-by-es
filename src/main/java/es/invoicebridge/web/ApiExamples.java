package es.invoicebridge.web;

import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.media.MediaType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ApiExamples {
    private static final String DATE = "2026-01-15T10:00:00Z";
    private static final Map<String, Object> COMPANY = Map.of("name", "Taller Norte");
    private static final Map<String, Object> CUSTOMER = Map.of(
            "companyId", 1, "name", "Librería Sur", "email", "sur@example.org");
    private static final Map<String, Object> LINE = Map.of(
            "description", "Servicio", "quantity", 2, "unitPrice", 10, "discountPercent", 10, "taxPercent", 21);
    private static final Map<String, Object> TOTALS = Map.of(
            "gross", 20, "discount", 2, "net", 18, "tax", 3.78, "amount", 21.78);
    private static final Map<String, Object> INVOICE = Map.of(
            "id", 2, "companyId", 1, "customerId", 1, "number", "F-002", "amount", 21.78,
            "createdAt", DATE, "status", "PENDING", "attempts", 0);

    private ApiExamples() {}

    static void request(String operation, MediaType json) {
        switch (operation) {
            case "createCompany" -> json.addExamples("company", new Example().value(COMPANY));
            case "createCustomer" -> json.addExamples("customer", new Example().value(CUSTOMER));
            case "createInvoice" -> {
                json.addExamples("amount", new Example().summary("Importe directo").value(
                        Map.of("customerId", 1, "number", "F-001", "amount", 42.75)));
                json.addExamples("lines", new Example().summary("Desglose").value(
                        Map.of("customerId", 1, "number", "F-002", "lines", List.of(LINE))));
            }
            case "sendInvoice" -> json.addExamples("send", new Example().value(Map.of("provider", "RECOVER")));
        }
    }

    static Object response(String operation) {
        return switch (operation) {
            case "createCompany" -> merge(COMPANY, Map.of("id", 1));
            case "listCompanies" -> List.of(response("createCompany"));
            case "createCustomer" -> merge(CUSTOMER, Map.of("id", 1));
            case "listCustomers" -> List.of(response("createCustomer"));
            case "createInvoice" -> INVOICE;
            case "listInvoices" -> List.of(INVOICE);
            case "getInvoice" -> merge(INVOICE, Map.of("lines", List.of(merge(LINE, TOTALS)), "totals", TOTALS));
            case "sendInvoice" -> merge(INVOICE, Map.of("status", "SENT", "attempts", 2));
            case "listOperations" -> List.of(Map.of("id", 1, "createdAt", DATE, "actor", "demo-01",
                    "action", "CREATE_COMPANY", "resourceId", 1));
            default -> throw new IllegalArgumentException("Falta ejemplo de " + operation);
        };
    }

    private static Map<String, Object> merge(Map<String, Object> base, Map<String, Object> fields) {
        var result = new LinkedHashMap<>(base);
        result.putAll(fields);
        return result;
    }
}
