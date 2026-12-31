package es.invoicebridge;

import es.invoicebridge.integrations.api.Provider;
import es.invoicebridge.invoices.internal.QueueDriver;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bridge;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "bridge.delivery.workers=0"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import({JwtIssuer.class, QueueDriver.class})
class InvoiceApiTest {
    private final JwtIssuer.Accounts accounts = new JwtIssuer.Accounts();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired QueueDriver queue;

    @Test
    void listsCreatedCompaniesAndCustomersWithTheirPublicFields() throws Exception {
        long company = company("  Bridge  ");
        long customer = customer(company, "client");
        mvc.perform(get("/api/companies").header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + company + ")].name", hasItem("Bridge")));
        mvc.perform(get("/api/customers").header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + customer + " && @.companyId == " + company
                        + " && @.name == 'client')].email", hasItem("client@example.org")));
    }

    @Test
    void rejectsMalformedInputsAndUnknownReferences() throws Exception {
        mvc.perform(write("/api/companies", """
                {"name":"  "}
                """)).andExpect(status().isBadRequest());
        mvc.perform(write("/api/customers", """
                {"companyId":1,"name":"Unknown","email":"invalid"}
                """)).andExpect(status().isBadRequest());
        mvc.perform(write("/api/customers", """
                {"companyId":9223372036854775807,"name":"Unknown","email":"unknown@example.org"}
                """)).andExpect(status().isNotFound());
        mvc.perform(get("/api/invoices/{id}", Long.MAX_VALUE).header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isNotFound());
        String send = "/api/invoices/" + Long.MAX_VALUE + "/send";
        mvc.perform(write(send, "{\"provider\":\"UNKNOWN\"}")).andExpect(status().isBadRequest());
        mvc.perform(write(send, "{\"provider\":\"SUCCESS\"}")).andExpect(status().isNotFound());
    }

    @Test
    void rollsBackInvoiceWhenItsOperationCannotBeRecorded() throws Exception {
        long customer = customer(company("Rollback"), "rollback");
        long lastOperation = jdbc.queryForObject("select max(id) from operation", Long.class);
        jdbc.execute("alter table operation add constraint reject_invoice_log check "
                + "(action <> 'CREATE_INVOICE' or id <= " + lastOperation + ")");
        try {
            mvc.perform(write("/api/invoices", invoice(customer, "ROLLBACK-1", "25.00")))
                    .andExpect(status().isConflict());
            assertThat(jdbc.queryForObject("select count(*) from invoice where customer_id = ?",
                    Long.class, customer)).isZero();
        } finally {
            jdbc.execute("alter table operation drop constraint reject_invoice_log");
        }
    }

    @Test
    void keepsRecordedAttemptsAndRecoversTheDeliveryWhenItsConfirmationFails() throws Exception {
        long customer = customer(company("Atomic"), "atomic");
        long id = create("/api/invoices", invoice(customer, "ATOMIC-1", "25.00"));
        jdbc.execute("alter table operation add constraint reject_recovery_log check "
                + "(action <> 'SEND_RECOVER_SENT' or resource_id <> " + id + ")");
        try {
            send(id, "RECOVER").andExpect(status().isAccepted());
            assertThat(queue.run(Provider.RECOVER)).isTrue();
            queue.advance(Duration.ofSeconds(5));
            assertThatThrownBy(() -> queue.run(Provider.RECOVER)).isInstanceOf(DataIntegrityViolationException.class);
            mvc.perform(get("/api/invoices/{id}", id).header(AUTHORIZATION, accounts.reader()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.attempts").value(1))
                    .andExpect(jsonPath("$.status").value("PROCESSING"));
            assertThat(jdbc.queryForList(
                    "select action from operation where resource_id = ? and action like 'SEND%'",
                    String.class, id)).containsExactly("SEND_RECOVER_FAILED");
        } finally {
            jdbc.execute("alter table operation drop constraint reject_recovery_log");
        }
        // La reserva sigue vigente hasta caducar, igual que si el proceso hubiera caído antes de confirmar.
        String key = "select idempotency_key from delivery where invoice_id = ? and status = 'ACTIVE'";
        var original = jdbc.queryForObject(key, UUID.class, id);
        send(id, "RECOVER").andExpect(status().isConflict());
        assertThat(queue.run(Provider.RECOVER)).isFalse();
        queue.advance(Duration.ofSeconds(30));
        // El segundo intento se repite con el mismo ordinal y se cuenta una sola vez.
        assertThat(queue.run(Provider.RECOVER)).isTrue();
        assertInvoice(id, "SENT", 2);
        assertThat(jdbc.queryForObject(key.replace("ACTIVE", "SENT"), UUID.class, id)).isEqualTo(original);
        mvc.perform(get("/api/operations").header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.resourceId == " + id +
                        " && @.action == 'SEND_RECOVER_FAILED')].id", hasSize(1)))
                .andExpect(jsonPath("$[?(@.resourceId == " + id +
                        " && @.action == 'SEND_RECOVER_SENT')].createdAt", hasSize(1)));
    }

    @Test
    void requiresCredentialsAndRestrictsReaderToQueries() throws Exception {
        mvc.perform(get("/api/invoices")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/invoices").header(AUTHORIZATION, basic("admin", "incorrect")))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/companies").header(AUTHORIZATION, accounts.reader())
                        .contentType(APPLICATION_JSON).content("{\"name\":\"Forbidden\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/invoices").header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isOk());
    }

    @Test
    void rejectsBrowserFormSubmissionsEvenForAdmin() throws Exception {
        mvc.perform(post("/api/companies").header(AUTHORIZATION, accounts.admin())
                        .contentType("application/x-www-form-urlencoded").content("name=Blocked"))
                .andExpect(status().isUnsupportedMediaType());
        mvc.perform(post("/api/companies").header(AUTHORIZATION, accounts.admin()))
                .andExpect(status().isUnsupportedMediaType());
    }

    @Test
    void sendsInvoiceAndMakesResultAvailableToReader() throws Exception {
        long company = company("North");
        long customer = customer(company, "north");
        var response = mvc.perform(write("/api/invoices", invoice(customer, " N-001 ", "42.75")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andExpect(jsonPath("$.companyId").value(company))
                .andExpect(jsonPath("$.customerId").value(customer))
                .andExpect(jsonPath("$.createdAt").isString())
                .andExpect(jsonPath("$.number").value("N-001"))
                .andExpect(jsonPath("$.amount").value(42.75))
                .andExpect(jsonPath("$.attempts").value(0))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn().getResponse();
        long id = mapper.readTree(response.getContentAsByteArray()).get("id").asLong();
        send(id, "SUCCESS").andExpect(status().isAccepted())
                .andExpect(header().string("Location", "/api/invoices/" + id))
                .andExpect(jsonPath("$.status").value("QUEUED"));
        // Sin trabajadores se aceptan envíos y nadie los procesa.
        assertThat(queue.isRunning()).isFalse();
        assertInvoice(id, "QUEUED", 0);
        queue.finish();
        mvc.perform(get("/api/invoices/{id}", id).header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.number").value("N-001"))
                .andExpect(jsonPath("$.amount").value(42.75))
                .andExpect(jsonPath("$.status").value("SENT"));
        mvc.perform(get("/api/invoices").header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].number", hasItem("N-001")));
    }

    @Test
    void persistsFailureAfterThreeAttemptsAndRecordsOperations() throws Exception {
        long customer = customer(company("South"), "south");
        long id = create("/api/invoices", invoice(customer, "S-001", "12.99"));
        send(id, "FAIL").andExpect(status().isAccepted());
        queue.finish();
        mvc.perform(get("/api/invoices/{id}", id).header(AUTHORIZATION, accounts.admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.attempts").value(3));
        mvc.perform(get("/api/operations").header(AUTHORIZATION, accounts.admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.resourceId == " + id +
                        " && @.action == 'QUEUE_FAIL' && @.actor == 'admin')]").value(hasSize(1)))
                .andExpect(jsonPath("$[?(@.resourceId == " + id +
                        " && @.action == 'SEND_FAIL_FAILED' && @.actor == 'admin')]").value(hasSize(3)));
        send(id, "SUCCESS").andExpect(status().isAccepted())
                .andExpect(jsonPath("$.attempts").value(3))
                .andExpect(jsonPath("$.status").value("QUEUED"));
        queue.finish();
        assertInvoice(id, "SENT", 4);
        send(id, "SUCCESS").andExpect(status().isConflict());
        assertInvoice(id, "SENT", 4);
    }

    @Test
    void localModeLeavesHttpJobsInTheQueue() throws Exception {
        long id = create("/api/invoices", invoice(customer(company("Modo"), "modo"), "M-001", "12.99"));
        send(id, "SUCCESS").andExpect(status().isAccepted());
        // Equivale a que aceptara el trabajo una instancia en modo HTTP con esta misma base.
        jdbc.update("update delivery set gateway = 'HTTP' where invoice_id = ? and gateway = 'LOCAL'", id);
        queue.finish();
        assertInvoice(id, "QUEUED", 0);
        send(id, "SUCCESS").andExpect(status().isConflict());
        jdbc.update("update delivery set gateway = 'LOCAL' where invoice_id = ? and next_run_at is not null", id);
        queue.finish();
        assertInvoice(id, "SENT", 1);
    }

    @Test
    void numbersAreUniqueWithinEachCompanyAcrossCustomers() throws Exception {
        long company = company("East");
        long first = customer(company, "east1");
        long second = customer(company, "east2");
        long third = customer(company("West"), "west");
        create("/api/invoices", invoice(first, "2026-001", "19.50"));
        mvc.perform(write("/api/invoices", invoice(second, "2026-001", "33.00")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Conflicto de datos. Comprueba la numeración."));
        create("/api/invoices", invoice(third, "2026-001", "19.50"));
    }

    @Test
    void rejectsInvalidAmountsAndMissingCustomers() throws Exception {
        long customer = customer(company("Central"), "central");
        mvc.perform(write("/api/invoices", invoice(customer, "C-001", "-0.01")))
                .andExpect(status().isBadRequest());
        mvc.perform(write("/api/invoices", invoice(customer, "C-003", "0.001")))
                .andExpect(status().isBadRequest());
        mvc.perform(write("/api/invoices", invoice(Long.MAX_VALUE, "C-002", "50")))
                .andExpect(status().isNotFound());
    }

    private ResultActions send(long id, String provider) throws Exception {
        return mvc.perform(write("/api/invoices/" + id + "/send", "{\"provider\":\"" + provider + "\"}"));
    }

    private void assertInvoice(long id, String status, int attempts) throws Exception {
        mvc.perform(get("/api/invoices/{id}", id).header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(status))
                .andExpect(jsonPath("$.attempts").value(attempts));
    }

    private static final String LINE = """
            {"description":"  Servicio  ","quantity":2,"unitPrice":10,"taxPercent":21,"discountPercent":10}
            """;
    private static final String FRACTION = """
            {"description":"Unidad","quantity":0.125,"unitPrice":0.40,"taxPercent":10}
            """;

    @Test
    void exposesOrderedLinesOnlyOnAuthorizedDetailAndKeepsSummaryContract() throws Exception {
        long customer = customer(company("Detalle"), "detalle");
        String body = withLines(customer, LINE + "," + FRACTION);
        var summary = mvc.perform(write("/api/invoices", body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.amount").value(21.84))
                .andExpect(jsonPath("$.lines").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.totals").doesNotHaveJsonPath())
                .andReturn().getResponse();
        long id = mapper.readTree(summary.getContentAsByteArray()).get("id").asLong();
        String path = "/api/invoices/" + id;
        mvc.perform(get("/api/invoices").header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id))
                .andExpect(jsonPath("$[0].lines").doesNotHaveJsonPath())
                .andExpect(jsonPath("$[0].totals").doesNotHaveJsonPath());
        mvc.perform(get(path).header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines.length()").value(2))
                .andExpect(jsonPath("$.lines[0].description").value("Servicio"))
                .andExpect(jsonPath("$.lines[0].discountPercent").value(10.0))
                .andExpect(jsonPath("$.lines[0].taxPercent").value(21.0))
                .andExpect(jsonPath("$.lines[0].gross").value(20.0))
                .andExpect(jsonPath("$.lines[0].discount").value(2.0))
                .andExpect(jsonPath("$.lines[0].net").value(18.0))
                .andExpect(jsonPath("$.lines[0].tax").value(3.78))
                .andExpect(jsonPath("$.lines[0].amount").value(21.78))
                .andExpect(jsonPath("$.lines[1].description").value("Unidad"))
                .andExpect(jsonPath("$.lines[1].quantity").value(0.125))
                .andExpect(jsonPath("$.lines[1].unitPrice").value(0.4))
                .andExpect(jsonPath("$.lines[1].discountPercent").value(0.0))
                .andExpect(jsonPath("$.totals.gross").value(20.05))
                .andExpect(jsonPath("$.totals.discount").value(2.0))
                .andExpect(jsonPath("$.totals.net").value(18.05))
                .andExpect(jsonPath("$.totals.tax").value(3.79))
                .andExpect(jsonPath("$.totals.amount").value(21.84))
                .andExpect(jsonPath("$.amount").value(21.84));
        mvc.perform(post("/api/invoices").header(AUTHORIZATION, accounts.reader())
                        .contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());

        var outsider = new JwtIssuer.Accounts();
        outsider.include(company("Ajena"));
        mvc.perform(get(path).header(AUTHORIZATION, outsider.admin()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.lines").doesNotHaveJsonPath());
        mvc.perform(post("/api/invoices").header(AUTHORIZATION, outsider.admin())
                        .contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isNotFound());
    }

    @Test
    void acceptsOneHundredLinesWithZeroValueItemsAndMaximumPrice() throws Exception {
        long customer = customer(company("Máximo"), "maximo");
        String zero = """
                {"description":" %s ","quantity":999999.999,"unitPrice":0,"taxPercent":100}
                """.formatted("x".repeat(200));
        String items = String.join(",", Collections.nCopies(99, zero)) + """
                ,{"description":"Máximo","quantity":1,"unitPrice":999999999999.99,"taxPercent":0}
                """;
        long id = create("/api/invoices", withLines(customer, items));
        mvc.perform(get("/api/invoices/{id}", id).header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value(999999999999.99))
                .andExpect(jsonPath("$.lines.length()").value(100))
                .andExpect(jsonPath("$.lines[0].description").value("x".repeat(200)))
                .andExpect(jsonPath("$.lines[99].description").value("Máximo"));
    }

    @Test
    void refusesOversizedJsonBeforeWritingAnOtherwiseValidInvoice() throws Exception {
        long customer = customer(company("Carga"), "carga");
        mvc.perform(write("/api/invoices", withLines(customer, FRACTION) + " ".repeat(256 * 1024)))
                .andExpect(status().is(413));
        assertNoInvoicesOrAudit();
    }

    @Test
    void rejectsInvalidModesAndClientSuppliedAmountsWithoutWrites() throws Exception {
        long customer = customer(company("Modos"), "modos");
        String prefix = "{\"customerId\":" + customer + ",\"number\":\"L\"";
        for (String invalid : List.of("", ",\"amount\":1,\"lines\":null", ",\"amount\":null,\"lines\":[" + LINE + "]",
                ",\"amount\":1,\"totals\":null", ",\"lines\":[]", ",\"lines\":[null]",
                ",\"amount\":1,\"lines\":[" + LINE + "]", ",\"amount\":1,\"totals\":{}",
                ",\"lines\":[" + LINE + "],\"gross\":1")) {
            mvc.perform(write("/api/invoices", prefix + invalid + "}"))
                    .andExpect(status().isBadRequest());
        }
        for (String field : List.of("gross", "discount", "net", "tax", "amount")) {
            mvc.perform(write("/api/invoices", withLines(customer, LINE.replace("}", ",\"" + field + "\":1}"))))
                    .andExpect(status().isBadRequest());
        }
        assertNoInvoicesOrAudit();
    }

    @Test
    void rejectsInvalidLineDataExcessPrecisionZeroAndOverflowWithoutWrites() throws Exception {
        long customer = customer(company("Límites"), "limites");
        String high = line("2", "300000000000", "21", "10");
        for (String invalid : List.of(
                String.join(",", Collections.nCopies(101, LINE)),
                LINE.replace("Servicio", ""), LINE.replace("Servicio", "x".repeat(201)),
                LINE.replace("Servicio", "\\u0000"), LINE.replace("\"taxPercent\":21,", ""),
                line("1e2147483647", "1", "0", "0"), line("0", "1", "0", "0"), line("0.0001", "1", "0", "0"),
                line("1000000", "1", "0", "0"), line("1", "-1", "0", "0"),
                line("1", "0.001", "0", "0"), line("1", "1000000000000", "0", "0"),
                line("1", "1", "100.01", "0"), line("1", "1", "-1", "0"),
                line("1", "1", "1.001", "0"), line("1", "1", "0", "100.01"),
                line("1", "1", "0", "-1"), line("1", "1", "0", "0.001"),
                line("1", "1", "0", "100"), line("1", "0", "0", "0"),
                line("4", "300000000000", "0", "90"), high + "," + high,
                line("2", "300000000000", "100", "10"))) {
            mvc.perform(write("/api/invoices", withLines(customer, invalid)))
                    .andExpect(status().isBadRequest());
        }
        assertNoInvoicesOrAudit();
    }

    private void assertNoInvoicesOrAudit() throws Exception {
        mvc.perform(get("/api/invoices").header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get("/api/operations").header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
    }

    private static String line(String quantity, String price, String tax, String discount) {
        return """
                {"description":"Test","quantity":%s,"unitPrice":%s,"taxPercent":%s,"discountPercent":%s}
                """.formatted(quantity, price, tax, discount);
    }

    private String withLines(long customer, String lines) {
        return """
                {"customerId":%d,"number":"L","lines":[%s]}
                """.formatted(customer, lines);
    }

    private long company(String name) throws Exception {
        long id = create("/api/companies", "{\"name\":\"" + name + "\"}");
        accounts.include(id);
        return id;
    }

    private long customer(long companyId, String name) throws Exception {
        return create("/api/customers", """
                {"companyId":%d,"name":"%s","email":"%s@example.org"}
                """.formatted(companyId, name, name));
    }

    private static String invoice(long customerId, String number, String amount) {
        return """
                {"customerId":%d,"number":"%s","amount":%s}
                """.formatted(customerId, number, amount);
    }

    private long create(String url, String json) throws Exception {
        var response = mvc.perform(write(url, json))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray()).get("id").asLong();
    }

    private MockHttpServletRequestBuilder write(String url, String json) {
        return post(url).header(AUTHORIZATION, accounts.admin()).contentType(APPLICATION_JSON).content(json);
    }

    private static String basic(String user, String password) {
        return "Basic " + HttpHeaders.encodeBasicAuth(user, password, null);
    }
}
