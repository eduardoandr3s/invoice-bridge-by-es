package es.invoicebridge;

import es.invoicebridge.integrations.api.Provider;
import es.invoicebridge.invoices.internal.QueueDriver;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "bridge.delivery.workers=0")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import({JwtIssuer.class, QueueDriver.class})
class PostgresBillingIT extends PostgresTestSupport {
    private final JwtIssuer.Accounts accounts = new JwtIssuer.Accounts();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired Flyway flyway;
    @Autowired QueueDriver queue;

    @Test
    void installsAllMigrationsOnPostgres17() {
        assertThat(jdbc.queryForObject("show server_version_num", Integer.class))
                .isBetween(170000, 179999);
        flyway.validate();
        assertThat(flyway.info().applied()).isNotEmpty();
        assertThat(flyway.info().pending()).isEmpty();
    }

    @Test
    void scopesInvoiceNumbersToCompanyAcrossCustomers() throws Exception {
        long company = company("North");
        long first = customer(company, "first");
        long second = customer(company, "second");
        long other = customer(company("South"), "third");

        create(invoice(first));
        mvc.perform(invoice(second)).andExpect(status().isConflict());
        create(invoice(other));
        assertThat(jdbc.queryForObject("select count(*) from invoice where company_id = ?", Long.class, company))
                .isEqualTo(1L);
    }

    @Test
    void rollsBackHeaderLinesAndAuditAndPreservesCompanyNumbering() throws Exception {
        long company = company("Detalle");
        long buyer = customer(company, "detalle");
        long before = jdbc.queryForObject("select count(*) from invoice_line", Long.class);
        jdbc.execute("alter table invoice_line add constraint reject_second check (description <> 'Segunda')");
        try {
            mvc.perform(withLines(buyer)).andExpect(status().isConflict());
            assertNoPartialInvoice(company, before);
        } finally {
            jdbc.execute("alter table invoice_line drop constraint reject_second");
        }

        jdbc.execute("alter table operation add constraint reject_creation check "
                + "(company_id <> " + company + " or action <> 'CREATE_INVOICE')");
        try {
            mvc.perform(withLines(buyer)).andExpect(status().isConflict());
            assertNoPartialInvoice(company, before);
        } finally {
            jdbc.execute("alter table operation drop constraint reject_creation");
        }

        long id = create(withLines(buyer));
        assertThat(jdbc.queryForList("select description from invoice_line where invoice_id=? order by position",
                String.class, id)).containsExactly("Primera", "Segunda");
        assertThat(jdbc.queryForObject("select amount from invoice where id=?", java.math.BigDecimal.class, id))
                .isEqualByComparingTo("0.12");
        mvc.perform(invoice(buyer)).andExpect(status().isConflict());
        create(withLines(customer(company("Otra"), "otra")));
    }

    private void assertNoPartialInvoice(long company, long previousLines) {
        assertThat(jdbc.queryForObject("select count(*) from invoice where company_id=?", Long.class, company))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from invoice_line", Long.class)).isEqualTo(previousLines);
        assertThat(jdbc.queryForObject("select count(*) from operation where company_id=? and action='CREATE_INVOICE'",
                Long.class, company)).isZero();
    }

    private MockHttpServletRequestBuilder withLines(long buyer) {
        return write("/api/invoices", """
                {"customerId":%d,"number":"F-001","lines":[
                  {"description":"Primera","quantity":1,"unitPrice":0.05,"taxPercent":10},
                  {"description":"Segunda","quantity":1,"unitPrice":0.05,"taxPercent":10}]}
                """.formatted(buyer));
    }

    @Test
    void keepsTheFirstAttemptAndRecoversOnceTheLeaseExpiresWhenConfirmationFails() throws Exception {
        long id = create(invoice(customer(company("Rollback"), "rollback")));
        jdbc.execute("alter table operation add constraint reject_recovery check "
                + "(resource_id <> " + id + " or action <> 'SEND_RECOVER_SENT')");
        try {
            assertThat(send(id, "RECOVER")).isEqualTo(202);
            assertThat(queue.run(Provider.RECOVER)).isTrue();
            queue.advance(Duration.ofSeconds(5));
            assertThatThrownBy(() -> queue.run(Provider.RECOVER)).isInstanceOf(DataIntegrityViolationException.class);
            assertInvoice(id, "PROCESSING", 1);
            assertThat(deliveryActions(id)).containsExactly("QUEUE_RECOVER", "SEND_RECOVER_FAILED");
        } finally {
            jdbc.execute("alter table operation drop constraint reject_recovery");
        }
        // La confirmación fallida deja la reserva vigente. Nadie más interviene hasta que caduca y conserva la clave.
        String key = "select idempotency_key from delivery where invoice_id = ? and status = ?";
        var original = jdbc.queryForObject(key, UUID.class, id, "ACTIVE");
        assertThat(send(id, "RECOVER")).isEqualTo(409);
        assertThat(queue.run(Provider.RECOVER)).isFalse();
        assertInvoice(id, "PROCESSING", 1);
        queue.advance(Duration.ofSeconds(30));
        assertThat(send(id, "SUCCESS")).isEqualTo(409);
        assertThat(send(id, "RECOVER")).isEqualTo(409);
        assertThat(queue.run(Provider.RECOVER)).isTrue();
        assertInvoice(id, "SENT", 2);
        assertThat(deliveryActions(id)).containsExactly("QUEUE_RECOVER", "SEND_RECOVER_FAILED", "SEND_RECOVER_SENT");
        assertThat(jdbc.queryForObject(key, UUID.class, id, "SENT")).isEqualTo(original);
    }

    @Test
    void savesNoPartialJobWhenTheRequestCannotBeAudited() throws Exception {
        long id = create(invoice(customer(company("Auditoria"), "auditoria")));
        jdbc.execute("alter table operation add constraint reject_queue check "
                + "(resource_id <> " + id + " or action <> 'QUEUE_SUCCESS')");
        try {
            assertThat(send(id, "SUCCESS")).isEqualTo(409);
        } finally {
            jdbc.execute("alter table operation drop constraint reject_queue");
        }
        assertInvoice(id, "PENDING", 0);
        assertThat(jdbc.queryForObject("select count(*) from delivery where invoice_id = ?", Long.class, id)).isZero();
        assertThat(deliveryActions(id)).isEmpty();
        assertThat(send(id, "SUCCESS")).isEqualTo(202);
        queue.finish();
        assertInvoice(id, "SENT", 1);
    }

    @Test
    void serializesTwoRequestsOnSeparatePostgresConnections() throws Exception {
        long id = create(invoice(customer(company("Concurrent"), "concurrent")));
        try (var workers = Executors.newFixedThreadPool(2)) {
            var requests = transactions.execute(tx -> {
                // Retener la fila hasta observar las dos conexiones esperando el bloqueo.
                jdbc.queryForObject("select id from invoice where id = ? for update", Long.class, id);
                // Un lector debe recibir 403 sin esperar a que el administrador libere la fila.
                var reader = workers.submit(() -> mvc.perform(post("/api/invoices/" + id + "/send")
                                .header(HttpHeaders.AUTHORIZATION, accounts.reader())
                                .contentType(APPLICATION_JSON).content("{\"provider\":\"SUCCESS\"}"))
                        .andReturn().getResponse().getStatus());
                await().atMost(Duration.ofSeconds(5)).until(reader::isDone);
                assertThat(reader.resultNow()).isEqualTo(403);
                var first = workers.submit(() -> send(id, "SUCCESS"));
                var second = workers.submit(() -> send(id, "SUCCESS"));
                await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                        assertThat(jdbc.queryForObject("""
                                select count(*) from pg_stat_activity
                                where datname = current_database() and wait_event_type = 'Lock'
                                and query ilike '%invoice%'
                                """, Long.class)).isEqualTo(2L));
                return List.of(first, second);
            });
            assertThat(List.of(requests.getFirst().get(15, TimeUnit.SECONDS),
                    requests.getLast().get(15, TimeUnit.SECONDS))).containsExactlyInAnyOrder(202, 409);
        }
        assertInvoice(id, "QUEUED", 0);
        assertThat(deliveryActions(id)).containsExactly("QUEUE_SUCCESS");
        assertThat(jdbc.queryForObject("select count(*) from delivery where invoice_id = ?", Long.class, id)).isEqualTo(1L);
        queue.finish();
        assertInvoice(id, "SENT", 1);
        assertThat(deliveryActions(id)).containsExactly("QUEUE_SUCCESS", "SEND_SUCCESS_SENT");
    }

    private int send(long id, String provider) throws Exception {
        return mvc.perform(write("/api/invoices/" + id + "/send", "{\"provider\":\"" + provider + "\"}"))
                .andReturn().getResponse().getStatus();
    }

    private void assertInvoice(long id, String status, int attempts) {
        assertThat(jdbc.queryForMap("select status, attempts from invoice where id = ?", id))
                .containsEntry("status", status).containsEntry("attempts", attempts);
    }

    private List<String> deliveryActions(long id) {
        return jdbc.queryForList("select action from operation where resource_id = ? "
                + "and action similar to '(QUEUE|SEND)%' order by id", String.class, id);
    }

    private long company(String name) throws Exception {
        long id = create(write("/api/companies", "{\"name\":\"" + name + "\"}"));
        accounts.include(id);
        return id;
    }

    private long customer(long company, String name) throws Exception {
        return create(write("/api/customers", """
                {"companyId":%d,"name":"%s","email":"%s@example.org"}
                """.formatted(company, name, name)));
    }

    private MockHttpServletRequestBuilder invoice(long customer) {
        return write("/api/invoices", """
                {"customerId":%d,"number":"F-001","amount":42.75}
                """.formatted(customer));
    }

    private long create(MockHttpServletRequestBuilder request) throws Exception {
        var response = mvc.perform(request).andExpect(status().isCreated()).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray()).get("id").asLong();
    }

    private MockHttpServletRequestBuilder write(String path, String json) {
        return post(path).header(HttpHeaders.AUTHORIZATION, accounts.admin()).contentType(APPLICATION_JSON).content(json);
    }
}
