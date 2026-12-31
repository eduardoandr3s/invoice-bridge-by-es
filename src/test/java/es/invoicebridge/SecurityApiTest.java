package es.invoicebridge;

import com.nimbusds.jose.JWSAlgorithm;
import es.invoicebridge.invoices.internal.QueueDriver;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static es.invoicebridge.JwtIssuer.bearer;
import static es.invoicebridge.JwtIssuer.claims;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.TEXT_PLAIN;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bridge;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "bridge.delivery.workers=0"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import({JwtIssuer.class, QueueDriver.class})
class SecurityApiTest {
    private final JwtIssuer.Accounts accounts = new JwtIssuer.Accounts();
    private static final String[] COMPANY = {"id", "name"};
    private static final String[] CUSTOMER = {"id", "companyId", "name", "email"};
    private static final String[] INVOICE = {"id", "companyId", "customerId", "number", "amount", "createdAt", "status", "attempts"};
    private static final String[] OPERATION = {"id", "createdAt", "actor", "action", "resourceId"};

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired QueueDriver queue;

    @ParameterizedTest
    @ValueSource(strings = {"/api/companies", "/api/customers", "/api/invoices", "/api/invoices/1/send"})
    void rejectsUnauthorizedOrNonJsonWritesBeforeBusinessValidation(String path) throws Exception {
        mvc.perform(post(path).contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(path).header(AUTHORIZATION, accounts.admin()).contentType(TEXT_PLAIN).content("{}"))
                .andExpect(status().isUnsupportedMediaType());
    }

    @Test
    @Transactional
    void exposesOnlyPublicFieldsAndRecordsTheAuthenticatedActorDespiteInjectedFields() throws Exception {
        long company = write("/api/companies", """
                {"name":"Demo","actor":"reader"}
                """, 201, COMPANY).get("id").asLong();
        accounts.include(company);
        long customer = write("/api/customers", """
                {"name":"Demo","email":"demo@example.org","companyId":%d,"actor":"reader"}
                """.formatted(company), 201, CUSTOMER).get("id").asLong();
        var invoice = write("/api/invoices", """
                {"customerId":%d,"number":"SEC-01","amount":42,"actor":"reader",
                 "companyId":-1,"attempts":15,"status":"SENT"}
                """.formatted(customer), 201, INVOICE);
        assertThat(invoice.get("companyId").asLong()).isEqualTo(company);
        assertThat(invoice.get("status").asString()).isEqualTo("PENDING");
        assertThat(invoice.get("attempts").asInt()).isZero();

        long id = invoice.get("id").asLong();
        String detail = "/api/invoices/" + id;
        write(detail + "/send", """
                {"provider":"SUCCESS","actor":"reader"}
                """, 202, INVOICE);
        // Los intentos se ejecutan sin usuario autenticado, dentro de la transacción de esta prueba.
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        queue.finish();

        readList("/api/companies", COMPANY);
        readList("/api/customers", CUSTOMER);
        readList("/api/invoices", INVOICE);
        assertThat(read(detail).propertyNames()).containsExactlyInAnyOrder(INVOICE);
        var operations = readList("/api/operations", OPERATION);
        assertActor(operations, "CREATE_COMPANY", company);
        assertActor(operations, "CREATE_CUSTOMER", customer);
        assertActor(operations, "CREATE_INVOICE", id);
        assertActor(operations, "QUEUE_SUCCESS", id);
        assertActor(operations, "SEND_SUCCESS_SENT", id);
    }

    @Test
    void rejectsInvalidSignaturesAlgorithmsAndClaims() throws Exception {
        var now = Instant.now();
        for (String token : List.of(
                "Bearer malformed",
                JwtIssuer.sign(claims("user"), JwtIssuer.generateKey(), JWSAlgorithm.RS256),
                JwtIssuer.sign(claims("user"), JwtIssuer.KEY, JWSAlgorithm.RS512),
                bearer(claims("user").issuer("https://other.example.org")),
                bearer(claims("user").audience("other")),
                bearer(claims("user").expirationTime(Date.from(now.minusSeconds(300)))),
                bearer(claims("user").notBeforeTime(Date.from(now.plusSeconds(180)))),
                bearer(claims("user").expirationTime(null)),
                bearer(claims("user").claim("iss", null)),
                bearer(claims("user").claim("aud", null)),
                bearer(claims(null)),
                bearer(claims(" ")),
                bearer(claims("a".repeat(256))),
                bearer(claims("actor\nadmin")),
                bearer(claims("user").claim("roles", "PLATFORM_ADMIN")),
                bearer(claims("user").claim("memberships", Map.of("01", "ADMIN"))),
                bearer(claims("user").claim("memberships", Map.of("9223372036854775808", "ADMIN"))),
                bearer(claims("user").claim("memberships", Map.of("1", "OWNER"))),
                bearer(claims("user").claim("memberships", Map.of("invalid", "ADMIN"))),
                bearer(claims("user").claim("memberships", "ADMIN")))) {
            var response = mvc.perform(get("/api/companies").header(AUTHORIZATION, token))
                    .andExpect(status().isUnauthorized()).andReturn().getResponse();
            assertThat(response.getContentAsString()).isEmpty();
        }
    }

    @Test
    void acceptsBearerHeaderWithoutCreatingSessionAndRejectsQueryToken() throws Exception {
        var token = bearer(claims("person"));
        mvc.perform(get("/api/companies").queryParam("access_token", token.substring(7)))
                .andExpect(status().isUnauthorized());
        var request = mvc.perform(get("/api/companies").header(AUTHORIZATION, token))
                .andExpect(status().isOk()).andReturn().getRequest();
        assertThat(request.getSession(false)).isNull();
    }

    @Test
    @Transactional
    void separatesPlatformAccessAndScopesAllQueriesAndWrites() throws Exception {
        var platform = accounts.admin();
        var a = tenant("North");
        var b = tenant("South");
        var mixed = bearer(claims("editor").claim("memberships",
                Map.of(a.key(), "ADMIN", b.key(), "READER")));
        var reader = bearer(claims("viewer").claim("memberships", Map.of(a.key(), "READER")));
        var admin = bearer(claims("owner").claim("memberships", Map.of(a.key(), "ADMIN")));

        for (String path : List.of("/api/companies", "/api/customers", "/api/invoices", "/api/operations")) {
            mvc.perform(get(path).header(AUTHORIZATION, platform))
                    .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
            mvc.perform(get(path).header(AUTHORIZATION, reader))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(path.endsWith("operations") ? 3 : 1));
        }
        mvc.perform(get("/api/companies").header(AUTHORIZATION, reader)).andExpect(jsonPath("$[0].id").value(a.company));
        mvc.perform(get("/api/customers").header(AUTHORIZATION, reader)).andExpect(jsonPath("$[0].id").value(a.customer));
        mvc.perform(get("/api/invoices").header(AUTHORIZATION, reader)).andExpect(jsonPath("$[0].id").value(a.invoice));
        var operations = mvc.perform(get("/api/operations").header(AUTHORIZATION, reader)).andReturn().getResponse();
        var audit = mapper.readTree(operations.getContentAsByteArray());
        assertActor(audit, "CREATE_COMPANY", a.company);
        assertActor(audit, "CREATE_CUSTOMER", a.customer);
        assertActor(audit, "CREATE_INVOICE", a.invoice);

        reject(admin, "/api/companies", "{\"name\":\"Extra\"}", 403);
        for (String token : List.of(platform, reader, admin, mixed)) {
            int statusCode = token.equals(mixed) ? 403 : 404;
            if (statusCode == 404) {
                mvc.perform(get(b.detail()).header(AUTHORIZATION, token)).andExpect(status().isNotFound());
            }
            reject(token, "/api/customers", customerBody(b.company), statusCode);
            reject(token, "/api/invoices", invoiceBody(b.customer, "EXTRA"), statusCode);
            reject(token, b.detail() + "/send", "{\"provider\":\"SUCCESS\"}", statusCode);
        }
        mvc.perform(get(b.detail()).header(AUTHORIZATION, mixed))
                .andExpect(status().isOk()).andExpect(jsonPath("$.attempts").value(0));
        mvc.perform(post(a.detail() + "/send").header(AUTHORIZATION, mixed)
                        .contentType(APPLICATION_JSON).content("{\"provider\":\"SUCCESS\"}"))
                .andExpect(status().isAccepted());
        queue.finish();
        mvc.perform(get(a.detail()).header(AUTHORIZATION, mixed))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.attempts").value(1));
        mvc.perform(get(b.detail()).header(AUTHORIZATION, mixed))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
        for (String action : List.of("QUEUE_SUCCESS", "SEND_SUCCESS_SENT")) {
            mvc.perform(get("/api/operations").header(AUTHORIZATION, reader))
                    .andExpect(jsonPath("$[?(@.action == '" + action + "')].actor", contains("editor")));
        }
        mvc.perform(get("/api/operations").header(AUTHORIZATION, mixed))
                .andExpect(jsonPath("$.length()").value(8));
    }

    private void reject(String token, String path, String json, int code) throws Exception {
        mvc.perform(post(path).header(AUTHORIZATION, token).contentType(APPLICATION_JSON).content(json))
                .andExpect(status().is(code));
    }

    private Tenant tenant(String name) throws Exception {
        long company = write("/api/companies", "{\"name\":\"" + name + "\"}", 201, COMPANY).get("id").asLong();
        accounts.include(company);
        long customer = write("/api/customers", customerBody(company), 201, CUSTOMER).get("id").asLong();
        long invoice = write("/api/invoices", invoiceBody(customer, "FIRST"), 201, INVOICE).get("id").asLong();
        return new Tenant(company, customer, invoice);
    }

    private static String customerBody(long company) {
        return """
                {"name":"demo","companyId":%d,"email":"demo@example.org"}
                """.formatted(company);
    }

    private static String invoiceBody(long customer, String number) {
        return """
                {"customerId":%d,"number":"%s","amount":42}
                """.formatted(customer, number);
    }

    private record Tenant(long company, long customer, long invoice) {
        String key() {
            return Long.toString(company);
        }

        String detail() {
            return "/api/invoices/" + invoice;
        }
    }

    private JsonNode write(String path, String body, int expectedStatus, String[] fields) throws Exception {
        var response = mvc.perform(post(path).header(AUTHORIZATION, accounts.admin())
                        .contentType(APPLICATION_JSON).content(body))
                .andExpect(status().is(expectedStatus)).andReturn().getResponse();
        var result = mapper.readTree(response.getContentAsByteArray());
        assertThat(result.propertyNames()).containsExactlyInAnyOrder(fields);
        return result;
    }

    private JsonNode read(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header(AUTHORIZATION, accounts.admin())).andExpect(status().isOk());
        var response = mvc.perform(get(path).header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isOk()).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray());
    }

    private JsonNode readList(String path, String[] fields) throws Exception {
        var rows = read(path);
        assertThat(rows.isArray()).isTrue();
        assertThat(rows.size()).isPositive();
        for (var row : rows) {
            assertThat(row.propertyNames()).containsExactlyInAnyOrder(fields);
        }
        return rows;
    }

    private void assertActor(JsonNode operations, String action, long resourceId) {
        assertThat(operations.valueStream()
                .filter(row -> row.get("action").asString().equals(action))
                .filter(row -> row.get("resourceId").asLong() == resourceId)
                .map(row -> row.get("actor").asString())).containsExactly("admin");
    }
}
