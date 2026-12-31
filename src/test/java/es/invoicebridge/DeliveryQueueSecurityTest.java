package es.invoicebridge;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.DeliveryRequest;
import es.invoicebridge.integrations.api.DeliveryResult;
import es.invoicebridge.integrations.api.Provider;
import es.invoicebridge.invoices.internal.QueueDriver;
import es.invoicebridge.operations.api.OperationLog;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.request.RequestContextHolder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static es.invoicebridge.JwtIssuer.bearer;
import static es.invoicebridge.JwtIssuer.claims;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.HOST;
import static org.springframework.http.HttpHeaders.LOCATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Permisos, identidad y aislamiento de la cola. Los trabajadores solo se ejecutan cuando la prueba los inicia. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:delivery-queue-security;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "bridge.delivery.mode=prueba",
        "bridge.delivery.retry-delays=0s,0s",
        "bridge.delivery.poll-interval=20ms",
        "logging.level.es.invoicebridge=TRACE"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import({JwtIssuer.class, QueueDriver.class, DeliveryQueueSecurityTest.Gateway.class})
@ExtendWith(OutputCaptureExtension.class)
class DeliveryQueueSecurityTest {
    private final JwtIssuer.Accounts accounts = new JwtIssuer.Accounts();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired Gateway gateway;
    @Autowired @Qualifier("deliveryWorker") SmartLifecycle worker;
    @Autowired QueueDriver queue;
    private long company;
    private long id;

    /** Proveedor de prueba. Anota la identidad visible en el hilo que realiza cada intento. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Gateway implements DeliveryGateway {
        final List<Object> identities = new CopyOnWriteArrayList<>();
        volatile DeliveryResult result;

        @Override
        public String mode() {
            return "PRUEBA";
        }

        @Override
        public Duration timeout() {
            return Duration.ofSeconds(1);
        }

        @Override
        public DeliveryResult deliver(DeliveryRequest request) {
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            identities.add(authentication == null && RequestContextHolder.getRequestAttributes() == null
                    ? "sin identidad" : "identidad heredada");
            return result;
        }
    }

    @BeforeEach
    void createInvoiceWithTheWorkersStopped() throws Exception {
        worker.stop();
        // Algunas pruebas dejan trabajos en la cola.
        jdbc.update("delete from delivery");
        gateway.identities.clear();
        gateway.result = DeliveryResult.accepted("recibo-1");
        company = create("/api/companies", Map.of("name", "Cola"));
        accounts.include(company);
        id = invoice(company);
    }

    @AfterEach
    void stopWorkers() {
        SecurityContextHolder.clearContext();
        worker.stop();
    }

    @Test
    void refusesReadersAndOutsidersInEveryStateWithoutSideEffects() throws Exception {
        assertRefusedWithoutSideEffects();

        send(accounts.admin(), "SUCCESS").andExpect(status().isAccepted());
        assertRefusedWithoutSideEffects();

        gateway.result = DeliveryResult.unreadable();
        process("FAILED");
        send(accounts.admin(), "RECOVER").andExpect(status().isConflict());
        assertRefusedWithoutSideEffects();

        gateway.result = DeliveryResult.accepted("recibo-1");
        send(accounts.admin(), "SUCCESS").andExpect(status().isAccepted());
        process("SENT");
        assertRefusedWithoutSideEffects();
    }

    /** La misma identidad administra las dos empresas. Ninguna solicitud de la primera la adelanta a la segunda. */
    @Test
    void requestsNeitherMoveNorMultiplyTheTurnOfTheirCompany() throws Exception {
        long other = create("/api/companies", Map.of("name", "Otra"));
        accounts.include(other);
        send(accounts.admin(), "SUCCESS").andExpect(status().isAccepted());
        assertThat(attended(1)).containsExactly(company);

        var turns = turns();
        for (int i = 0; i < 5; i++) {
            id = invoice(company);
            send(accounts.admin(), "SUCCESS").andExpect(status().isAccepted());
            send(accounts.admin(), "SUCCESS").andExpect(status().isConflict());
            send(accounts.admin(), "RECOVER").andExpect(status().isConflict());
            send(accounts.admin(), "ajeno").andExpect(status().isBadRequest());
            assertRefusedWithoutSideEffects();
        }
        assertThat(turns()).isEqualTo(turns);

        for (int i = 0; i < 2; i++) {
            id = invoice(other);
            send(accounts.admin(), "SUCCESS").andExpect(status().isAccepted());
        }
        assertThat(attended(5)).containsExactly(other, company, other, company, company);
    }

    @Test
    void pointsToTheInvoiceWithoutTrustingTheHostOfTheRequest() throws Exception {
        mvc.perform(request(accounts.admin(), Map.of("provider", "SUCCESS")).header(HOST, "ajeno.example.org")
                        .header("X-Forwarded-Host", "ajeno.example.org").header("Forwarded", "host=ajeno.example.org"))
                .andExpect(status().isAccepted()).andExpect(header().string(LOCATION, "/api/invoices/" + id));
    }

    @Test
    void deliversOnBehalfOfTheRequesterAfterTheTokenExpires() throws Exception {
        String token = bearer(claims("solicitante").claim("memberships", Map.of(Long.toString(company), "ADMIN"))
                .expirationTime(Date.from(Instant.now().plusSeconds(3))));
        send(token, "SUCCESS").andExpect(status().isAccepted());
        await().atMost(Duration.ofSeconds(15)).until(() ->
                mvc.perform(get("/api/invoices/" + id).header(AUTHORIZATION, token)).andReturn().getResponse().getStatus() == 401);

        // Los hilos se crean desde uno que ya tiene otra identidad y no deben heredarla.
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("ajeno", "ajena", "PLATFORM_ADMIN"));
        process("SENT");
        assertThat(gateway.identities).containsExactly("sin identidad");
        assertThat(history()).containsExactly("QUEUE_SUCCESS solicitante " + company, "SEND_SUCCESS_SENT solicitante " + company);
        mvc.perform(get("/api/invoices/" + id).header(AUTHORIZATION, outsider())).andExpect(status().isNotFound());
        assertThat(read(outsider(), "/api/operations").size()).isZero();
    }

    @Test
    void attributesEachAttemptToWhoeverRequestedIt() throws Exception {
        gateway.result = DeliveryResult.noResponse();
        send(administrator("primera"), "SUCCESS").andExpect(status().isAccepted());
        send(administrator("segunda"), "SUCCESS").andExpect(status().isConflict());
        process("FAILED");
        gateway.result = DeliveryResult.accepted("recibo-1");
        send(administrator("segunda"), "SUCCESS").andExpect(status().isAccepted());
        process("SENT");

        String first = " primera " + company;
        String second = " segunda " + company;
        assertThat(history()).containsExactly("QUEUE_SUCCESS" + first, "SEND_SUCCESS_UNCERTAIN" + first,
                "SEND_SUCCESS_UNCERTAIN" + first, "SEND_SUCCESS_UNCERTAIN" + first,
                "QUEUE_SUCCESS" + second, "SEND_SUCCESS_SENT" + second);
    }

    @Test
    void takesTheActorAndTheCompanyFromTheTokenAndTheInvoice() throws Exception {
        long other = create("/api/companies", Map.of("name", "Otra"));
        mvc.perform(request(administrator("solicitante"), Map.of("provider", "SUCCESS", "actor", "ajeno", "subject", "ajeno",
                "companyId", other, "attempt", 3))).andExpect(status().isAccepted());
        assertThat(jdbc.queryForMap("select actor, company_id, attempt from delivery where invoice_id = ?", id))
                .containsEntry("actor", "solicitante").containsEntry("company_id", company).containsEntry("attempt", 1);
        process("SENT");
        assertThat(history()).containsExactly("QUEUE_SUCCESS solicitante " + company, "SEND_SUCCESS_SENT solicitante " + company);
    }

    @Test
    void onlyTheQueueRecordsOperationsOnBehalfOfAnotherUser() {
        noClasses().that().doNotHaveFullyQualifiedName("es.invoicebridge.invoices.internal.DeliveryQueue")
                .and().doNotImplement(OperationLog.class)
                .should().callMethod(OperationLog.class, "record", long.class, String.class, String.class, long.class)
                .check(new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                        .importPackagesOf(InvoiceBridge.class));
    }

    @Test
    void neverStoresNorLogsTheToken(CapturedOutput output) throws Exception {
        var tokens = new ArrayList<String>();
        for (var result : List.of(DeliveryResult.unavailable(), DeliveryResult.noResponse(), DeliveryResult.accepted("recibo-1"))) {
            tokens.add(accounts.admin());
            gateway.result = result;
            send(tokens.getLast(), "SUCCESS").andExpect(status().isAccepted());
            process(result.status() == DeliveryResult.Status.SENT ? "SENT" : "FAILED");
        }
        // El volcado incluye todas las tablas, también las de Flyway.
        String database = String.join("\n", jdbc.queryForList("script", String.class));
        assertThat(database).contains("QUEUE_SUCCESS", "recibo-1");
        for (String token : tokens) {
            var parts = token.substring("Bearer ".length()).split("\\.");
            assertThat(parts).hasSize(3);
            assertThat(database).doesNotContain(parts);
            assertThat(output.getAll()).doesNotContain(parts);
        }
    }

    @Test
    void databaseRejectsJobsWithoutAReliableOwner() throws Exception {
        long other = create("/api/companies", Map.of("name", "Otra"));
        send(accounts.admin(), "SUCCESS").andExpect(status().isAccepted());
        var before = snapshot();
        for (String change : List.of("company_id = " + other, "company_id = null", "actor = null", "attempt = 0",
                "attempt = 4", "status = 'FAILED', active_invoice_id = null")) {
            assertThatThrownBy(() -> jdbc.update("update delivery set " + change + " where invoice_id = ?", id))
                    .as(change).isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(snapshot()).isEqualTo(before);
    }

    /** Un lector recibe 403 y una identidad ajena la misma respuesta que con una factura inexistente. */
    private void assertRefusedWithoutSideEffects() throws Exception {
        var before = snapshot();
        for (String provider : List.of("SUCCESS", "RECOVER")) {
            send(accounts.reader(), provider).andExpect(status().isForbidden()).andExpect(jsonPath("$.detail").doesNotExist());
            var foreign = send(outsider(), provider).andExpect(status().isNotFound())
                    .andExpect(header().doesNotExist(LOCATION)).andReturn().getResponse();
            var missing = mvc.perform(post("/api/invoices/999999999/send").header(AUTHORIZATION, outsider())
                            .contentType(APPLICATION_JSON).content("{\"provider\":\"" + provider + "\"}"))
                    .andExpect(status().isNotFound()).andReturn().getResponse();
            assertThat(foreign.getContentAsString().replace("/" + id + "/", "/999999999/"))
                    .isEqualTo(missing.getContentAsString());
        }
        assertThat(snapshot()).isEqualTo(before);
    }

    private List<Map<String, Object>> snapshot() {
        var rows = new ArrayList<Map<String, Object>>();
        for (String table : List.of("invoice", "delivery", "operation")) {
            rows.addAll(jdbc.queryForList("select * from " + table + " order by id"));
        }
        rows.addAll(turns());
        return rows;
    }

    private List<Map<String, Object>> turns() {
        return jdbc.queryForList("select * from delivery_turn order by provider, company_id");
    }

    /** Ejecuta con un solo hilo los intentos indicados y devuelve la empresa de cada uno. */
    private List<Long> attended(int attempts) {
        long last = jdbc.queryForObject("select max(id) from operation", Long.class);
        for (int i = 0; i < attempts; i++) {
            assertThat(queue.run(Provider.SUCCESS)).isTrue();
        }
        return jdbc.queryForList("select company_id from operation where id > ? order by id", Long.class, last);
    }

    private List<String> history() {
        return jdbc.queryForList("select action || ' ' || actor || ' ' || company_id from operation "
                + "where resource_id = ? and (action like 'QUEUE%' or action like 'SEND%') order by id", String.class, id);
    }

    /** Pone en marcha los trabajadores hasta que terminan la solicitud y los detiene. */
    private void process(String expected) {
        worker.start();
        try {
            await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(20)).until(() -> Set.of("SENT", "FAILED")
                    .contains(jdbc.queryForObject("select status from invoice where id = ?", String.class, id)));
        } finally {
            worker.stop();
        }
        assertThat(jdbc.queryForObject("select status from invoice where id = ?", String.class, id)).isEqualTo(expected);
    }

    private ResultActions send(String token, String provider) throws Exception {
        return mvc.perform(request(token, Map.of("provider", provider)));
    }

    private MockHttpServletRequestBuilder request(String token, Map<String, Object> body) {
        return post(URI.create("/api/invoices/" + id + "/send")).header(AUTHORIZATION, token)
                .contentType(APPLICATION_JSON).content(mapper.writeValueAsString(body));
    }

    private long invoice(long companyId) throws Exception {
        long customer = create("/api/customers",
                Map.of("companyId", companyId, "name", "Cliente", "email", "cliente@example.org"));
        return create("/api/invoices", Map.of("customerId", customer, "number", "F-" + customer, "amount", 42.75));
    }

    private long create(String path, Map<String, Object> body) throws Exception {
        var response = mvc.perform(post(path).header(AUTHORIZATION, accounts.admin()).contentType(APPLICATION_JSON)
                .content(mapper.writeValueAsString(body))).andExpect(status().isCreated()).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray()).get("id").asLong();
    }

    private JsonNode read(String token, String path) throws Exception {
        var response = mvc.perform(get(path).header(AUTHORIZATION, token)).andExpect(status().isOk()).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray());
    }

    private String administrator(String subject) {
        return bearer(claims(subject).claim("memberships", Map.of(Long.toString(company), "ADMIN")));
    }

    /** Administra otra empresa, sin acceso a la de la factura. */
    private static String outsider() {
        return bearer(claims("ajeno").claim("memberships", Map.of("999999", "ADMIN")));
    }
}
