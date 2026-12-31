package es.invoicebridge;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static es.invoicebridge.JwtIssuer.bearer;
import static es.invoicebridge.JwtIssuer.claims;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:http-delivery-security;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "bridge.delivery.mode=http",
        "bridge.delivery.http.allow-plaintext=true",
        "bridge.delivery.retry-delays=0s,0s",
        "bridge.delivery.poll-interval=20ms",
        "logging.level.es.invoicebridge=TRACE"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(JwtIssuer.class)
@ExtendWith(OutputCaptureExtension.class)
class HttpDeliverySecurityTest {
    private static final String COMPANY = "Empresa Confidencial";
    private static final String CUSTOMER = "Persona Reservada";
    private static final String EMAIL = "persona@reservada.example.org";
    private static final String REMOTE_TEXT = "texto-del-proveedor";
    private static final Reply ACCEPTED = new Reply(201, "{\"receiptId\":\"recibo-1\"}", Map.of());

    // Un único servidor atiende todas las rutas, de modo que cualquier llamada inesperada queda registrada.
    private static final List<Received> requests = new CopyOnWriteArrayList<>();
    private static volatile Reply reply;
    private static HttpServer remote;

    private final JwtIssuer.Accounts accounts = new JwtIssuer.Accounts();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;

    private record Reply(int status, String body, Map<String, String> headers) {}

    private record Received(String method, String path, Map<String, List<String>> headers, String body) {
        String header(String name) {
            assertThat(headers.get(name)).as(name).hasSize(1);
            return headers.get(name).getFirst();
        }
    }

    @BeforeAll
    static void startProvider() throws IOException {
        remote = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        remote.createContext("/", exchange -> {
            try (exchange) {
                var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                requests.add(new Received(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                        Map.copyOf(exchange.getRequestHeaders()), body));
                byte[] content = reply.body().getBytes(StandardCharsets.UTF_8);
                reply.headers().forEach(exchange.getResponseHeaders()::set);
                exchange.sendResponseHeaders(reply.status(), content.length == 0 ? -1 : content.length);
                exchange.getResponseBody().write(content);
            }
        });
        remote.start();
    }

    @AfterAll
    static void stopProvider() {
        remote.stop(0);
    }

    @DynamicPropertySource
    static void destinations(DynamicPropertyRegistry properties) {
        for (String alias : List.of("SUCCESS", "FAIL", "RECOVER")) {
            properties.add("bridge.delivery.http.providers." + alias + ".url", () -> remoteUrl("/" + alias));
            properties.add("bridge.delivery.http.providers." + alias + ".token", () -> credential(alias));
        }
    }

    @BeforeEach
    void acceptDeliveries() {
        requests.clear();
        reply = ACCEPTED;
    }

    @Test
    void sendsOnlyTheContractFieldsWithTheCredentialOfTheAlias() throws Exception {
        long id = invoice("SEC-DATOS");
        String token = accounts.admin();
        deliver(token, id, "SUCCESS", "SENT", 1);

        assertThat(requests).hasSize(1);
        var request = requests.getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/SUCCESS");
        assertThat(request.headers().keySet()).containsExactlyInAnyOrder("Authorization", "Idempotency-key",
                "Content-type", "Accept", "Content-length", "Host", "User-agent");
        assertThat(request.header("Authorization")).isEqualTo("Bearer " + credential("SUCCESS"));

        var document = mapper.readTree(request.body());
        assertThat(document.propertyNames()).containsExactlyInAnyOrder("invoiceId", "number", "amount", "currency");
        assertThat(document.get("number").asString()).isEqualTo("SEC-DATOS");
        assertThat(document.get("amount").decimalValue()).isEqualByComparingTo("42.50");
        assertThat(document.get("currency").asString()).isEqualTo("EUR");
        // Dos UUID aleatorios e independientes, sin relación con el ID interno.
        var reference = UUID.fromString(document.get("invoiceId").asString());
        var key = UUID.fromString(request.header("Idempotency-key"));
        assertThat(List.of(reference.version(), key.version())).containsOnly(4);
        assertThat(reference).isNotEqualTo(key);
        assertThat(request.toString()).doesNotContain(token.substring(7), COMPANY, CUSTOMER, EMAIL);
    }

    @Test
    void givesEachProviderItsOwnCredentialAndIdentifiers() throws Exception {
        long id = invoice("SEC-ALIAS");
        reply = new Reply(503, "", Map.of());
        deliver(accounts.admin(), id, "FAIL", "FAILED", 3);
        reply = ACCEPTED;
        deliver(accounts.admin(), id, "RECOVER", "SENT", 4);

        assertThat(requests).extracting(Received::path).containsExactly("/FAIL", "/FAIL", "/FAIL", "/RECOVER");
        assertThat(requests).allSatisfy(request -> assertThat(request.header("Authorization"))
                .isEqualTo("Bearer " + credential(request.path().substring(1))));
        assertThat(Set.copyOf(requests.stream().map(r -> r.header("Idempotency-key")).toList())).hasSize(2);
        assertThat(Set.copyOf(requests.stream().map(r -> mapper.readTree(r.body()).get("invoiceId").asString()).toList()))
                .hasSize(2);
    }

    @Test
    void neverTakesTheDestinationFromTheClient() throws Exception {
        long id = invoice("SEC-URL");
        for (String provider : List.of(remoteUrl("/SUCCESS"), "https://example.org", "//example.org", "SUCCESS@example.org",
                "../SUCCESS", "success", "")) {
            send(accounts.admin(), id, provider).andExpect(status().isBadRequest());
        }
        assertUntouched(id);

        var body = """
                {"provider":"SUCCESS","url":"%s","token":"ajeno","destination":{"url":"%s"}}
                """.formatted(remoteUrl("/ajeno"), remoteUrl("/ajeno"));
        mvc.perform(post(path(id)).header(AUTHORIZATION, accounts.admin()).header("Idempotency-Key", "ajena")
                .contentType(APPLICATION_JSON).content(body)).andExpect(status().isAccepted());
        assertFinished(id, "SENT", 1);
        assertThat(requests).singleElement().satisfies(request -> {
            assertThat(request.path()).isEqualTo("/SUCCESS");
            assertThat(request.header("Authorization")).isEqualTo("Bearer " + credential("SUCCESS"));
            assertThat(request.toString()).doesNotContain("ajen");
        });
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 303, 307, 308})
    void doesNotFollowRedirectsNorForwardCredentials(int code) throws Exception {
        long id = invoice("SEC-" + code);
        reply = new Reply(code, "", Map.of("Location", remoteUrl("/otro-destino")));
        deliver(accounts.admin(), id, "SUCCESS", "FAILED", 1);
        assertThat(requests).extracting(Received::path).containsExactly("/SUCCESS");
    }

    @Test
    void checksPermissionsBeforeQueueingOrCalling() throws Exception {
        long id = invoice("SEC-PERMISO");
        send(accounts.reader(), id, "SUCCESS").andExpect(status().isForbidden());
        send(outsider(), id, "SUCCESS").andExpect(status().isNotFound());
        send(bearer(claims("platform").claim("roles", List.of("PLATFORM_ADMIN"))), id, "SUCCESS")
                .andExpect(status().isNotFound());
        mvc.perform(post(path(id)).contentType(APPLICATION_JSON).content("{\"provider\":\"SUCCESS\"}"))
                .andExpect(status().isUnauthorized());
        assertUntouched(id);
    }

    @Test
    void explainsAPendingReconciliationOnlyToAdministratorsOfTheCompany() throws Exception {
        long id = invoice("SEC-CONFLICTO");
        reply = new Reply(200, "{}", Map.of());
        deliver(accounts.admin(), id, "SUCCESS", "FAILED", 1);
        var original = requests.getFirst();

        String conflict = send(accounts.admin(), id, "RECOVER").andExpect(status().isConflict())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(conflict).contains("SUCCESS").doesNotContain(credential("SUCCESS"), remoteUrl(""),
                original.header("Idempotency-key"), mapper.readTree(original.body()).get("invoiceId").asString());
        for (String provider : List.of("SUCCESS", "RECOVER")) {
            send(accounts.reader(), id, provider).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.detail").doesNotExist());
            send(outsider(), id, provider).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.detail").doesNotExist());
        }
        assertThat(requests).hasSize(1);
        assertThat(jdbc.queryForObject("select count(*) from delivery where next_run_at is not null", Long.class)).isZero();
    }

    @Test
    void keepsCredentialsIdentifiersAndRemoteContentOutOfLogsAndResponses(CapturedOutput output) throws Exception {
        String token = accounts.admin();
        var replies = List.of(ACCEPTED,
                new Reply(422, REMOTE_TEXT, Map.of("X-Detalle", REMOTE_TEXT)),
                new Reply(503, REMOTE_TEXT, Map.of()),
                new Reply(200, REMOTE_TEXT, Map.of()),
                new Reply(200, "{\"receiptId\":\"" + REMOTE_TEXT + "\\nSENT\"}", Map.of()),
                new Reply(302, "", Map.of("Location", remoteUrl("/" + REMOTE_TEXT))));
        for (int i = 0; i < replies.size(); i++) {
            long id = invoice("SEC-LOG-" + i);
            token = accounts.admin();
            reply = replies.get(i);
            send(token, id, "SUCCESS").andExpect(status().isAccepted());
            assertThat(finished(id).toString()).doesNotContain(REMOTE_TEXT, "recibo-1");
            assertThat(read("/api/operations").toString()).doesNotContain(REMOTE_TEXT, "recibo-1");
            assertThat(output.getAll()).doesNotContain(token.substring(7));
        }
        // La primera comprobación evita que la prueba pase con el registro desactivado.
        assertThat(output.getAll()).contains("Entrega a SUCCESS", "HTTP 422")
                .doesNotContain(credential("SUCCESS"), "SEC-LOG-", REMOTE_TEXT, "recibo-1", CUSTOMER, EMAIL, COMPANY);
        assertThat(requests).isNotEmpty().allSatisfy(request -> assertThat(output.getAll())
                .doesNotContain(request.header("Idempotency-key"), mapper.readTree(request.body()).get("invoiceId").asString()));
    }

    private void assertUntouched(long id) throws Exception {
        assertThat(requests).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from delivery where invoice_id = ?", Long.class, id)).isZero();
        var invoice = read("/api/invoices/" + id);
        assertThat(invoice.get("status").asString()).isEqualTo("PENDING");
        assertThat(invoice.get("attempts").asInt()).isZero();
        assertThat(read("/api/operations").toString()).doesNotContain("QUEUE_", "SEND_");
    }

    private void deliver(String token, long id, String provider, String status, int attempts) throws Exception {
        send(token, id, provider).andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("QUEUED"));
        assertFinished(id, status, attempts);
    }

    private void assertFinished(long id, String status, int attempts) throws Exception {
        var invoice = finished(id);
        assertThat(invoice.get("status").asString()).isEqualTo(status);
        assertThat(invoice.get("attempts").asInt()).isEqualTo(attempts);
    }

    /** Espera a que los trabajadores terminen la solicitud aceptada. */
    private JsonNode finished(long id) {
        return await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(20))
                .until(() -> read("/api/invoices/" + id),
                        invoice -> Set.of("SENT", "FAILED").contains(invoice.get("status").asString()));
    }

    private ResultActions send(String token, long id, String provider) throws Exception {
        return mvc.perform(post(path(id)).header(AUTHORIZATION, token).contentType(APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("provider", provider))));
    }

    private long invoice(String number) throws Exception {
        long company = create("/api/companies", Map.of("name", COMPANY));
        accounts.include(company);
        long customer = create("/api/customers", Map.of("companyId", company, "name", CUSTOMER, "email", EMAIL));
        return create("/api/invoices", Map.of("customerId", customer, "number", number, "amount", 42.5));
    }

    private long create(String path, Map<String, Object> body) throws Exception {
        var response = mvc.perform(post(path).header(AUTHORIZATION, accounts.admin()).contentType(APPLICATION_JSON)
                .content(mapper.writeValueAsString(body))).andExpect(status().isCreated()).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray()).get("id").asLong();
    }

    private JsonNode read(String path) throws Exception {
        var response = mvc.perform(get(path).header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isOk()).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray());
    }

    /** Administra otra empresa, sin acceso a la de la factura. */
    private static String outsider() {
        return bearer(claims("outsider").claim("memberships", Map.of("999999", "ADMIN")));
    }

    private static String path(long id) {
        return "/api/invoices/" + id + "/send";
    }

    private static String credential(String alias) {
        return "credencial-" + alias.toLowerCase();
    }

    private static String remoteUrl(String path) {
        return "http://127.0.0.1:" + remote.getAddress().getPort() + path;
    }
}
