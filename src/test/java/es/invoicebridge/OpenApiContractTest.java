package es.invoicebridge;

import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialects;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ActiveProfiles("local")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:openapi;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(JwtIssuer.class)
class OpenApiContractTest {
    private static final SchemaRegistry SCHEMAS = SchemaRegistry.withDefaultDialect(Dialects.getOpenApi31());
    private static final String INVOICES = "/api/invoices";
    private static final String DETAIL = INVOICES + "/{id}";
    private static final String SEND = DETAIL + "/send";
    private static final Map<String, String> OPERATIONS = Map.of(
            "GET /api/companies", "listCompanies", "POST /api/companies", "createCompany",
            "GET /api/customers", "listCustomers", "POST /api/customers", "createCustomer",
            "GET /api/invoices", "listInvoices", "POST /api/invoices", "createInvoice",
            "GET /api/invoices/{id}", "getInvoice", "POST /api/invoices/{id}/send", "sendInvoice",
            "GET /api/operations", "listOperations");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mappings;

    private final JwtIssuer.Accounts accounts = new JwtIssuer.Accounts();
    private JsonNode document;

    @BeforeEach
    void loadDocument() throws Exception {
        var response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse();
        document = mapper.readTree(response.getContentAsByteArray());
        assertThat(document.required("openapi").asString()).startsWith("3.1.");
    }

    @Test
    void matchesMvcMappingsAndStableOperationIds() {
        var actual = new HashSet<String>();
        for (var mapping : mappings.getHandlerMethods().keySet()) {
            for (String path : mapping.getPatternValues()) {
                if (path.startsWith("/api/")) {
                    for (var method : mapping.getMethodsCondition().getMethods()) {
                        actual.add(method.name() + " " + path);
                    }
                }
            }
        }
        var published = new HashMap<String, String>();
        for (var path : document.required("paths").properties()) {
            for (var item : path.getValue().properties()) {
                if (Set.of("get", "post", "put", "patch", "delete", "head", "options", "trace").contains(item.getKey())) {
                    var route = item.getKey().toUpperCase(Locale.ROOT) + " " + path.getKey();
                    published.put(route, item.getValue().required("operationId").asString());
                }
            }
        }
        assertThat(published.keySet()).containsExactlyInAnyOrderElementsOf(actual);
        assertThat(published).containsExactlyInAnyOrderEntriesOf(OPERATIONS);
    }

    @Test
    void describesBearerAuthorizationAndBusinessErrors() {
        var bearer = document.requiredAt("/components/securitySchemes/bearerAuth");
        assertThat(bearer.required("type").asString()).isEqualTo("http");
        assertThat(bearer.required("scheme").asString()).isEqualToIgnoringCase("bearer");
        for (var path : document.required("paths").properties()) {
            for (var method : List.of("get", "post")) {
                if (!path.getValue().has(method)) continue;
                var operation = path.getValue().required(method);
                var id = operation.required("operationId").asString();
                var security = operation.has("security") ? operation.get("security") : document.required("security");
                assertThat(security.size()).as(id).isPositive();
                for (var rule : security) assertThat(rule.has("bearerAuth")).as(id).isTrue();
                var codes = operation.required("responses").propertyNames();
                assertThat(codes).as(id).contains("401");
                if (method.equals("post")) assertThat(codes).as(id).contains("400", "403", "415");
                if (Set.of("createCustomer", "createInvoice", "getInvoice", "sendInvoice").contains(id)) {
                    assertThat(codes).as(id).contains("404");
                }
                if (id.equals("createInvoice")) assertThat(codes).contains("409", "413");
                if (id.equals("sendInvoice")) assertThat(codes).contains("202", "409").doesNotContain("200");
            }
        }
    }

    @Test
    void publishesEveryInvoiceStatus() {
        for (String schema : List.of("InvoiceView", "InvoiceDetail")) {
            assertThat(document.requiredAt("/components/schemas/" + schema + "/properties/status/enum").valueStream()
                    .map(JsonNode::asString)).as(schema)
                    .containsExactlyInAnyOrder("PENDING", "QUEUED", "PROCESSING", "RETRY_WAIT", "SENT", "FAILED");
        }
    }

    @Test
    void runsPublishedExamplesAndValidatesResponsesForBothInvoiceModes() throws Exception {
        var company = submit("/api/companies", "company", null, 201);
        accounts.include(company);
        var customer = submit("/api/customers", "customer", company, 201);
        var amount = submit(INVOICES, "amount", customer, 201);
        var lines = submit(INVOICES, "lines", customer, 201);
        assertThat(fetch(DETAIL, amount).has("lines")).isFalse();
        assertThat(fetch(DETAIL, lines).required("lines").size()).isPositive();
        assertThat(submit(SEND, "send", lines, 202)).isEqualTo(lines);
        // El trabajador real completa el envío. Cada estado consultado debe cumplir el contrato.
        await().atMost(Duration.ofSeconds(20)).until(() -> fetch(DETAIL, lines).required("status").asString(), "SENT"::equals);
        for (String list : List.of("/api/companies", "/api/customers", INVOICES, "/api/operations")) {
            assertThat(fetch(list).size()).as(list).isPositive();
        }
    }

    private long submit(String path, String name, Long id, int expected) throws Exception {
        var operation = document.required("paths").required(path).required("post");
        var media = operation.requiredAt("/requestBody/content/application~1json");
        var example = (ObjectNode) media.required("examples").required(name).required("value").deepCopy();
        validate(name, media, example);
        if (name.equals("customer")) example.put("companyId", id.longValue());
        if (path.equals(INVOICES)) example.put("customerId", id.longValue());
        var response = mvc.perform(post(path, id).header(AUTHORIZATION, accounts.admin())
                        .contentType(APPLICATION_JSON).content(mapper.writeValueAsBytes(example)))
                .andExpect(status().is(expected)).andReturn().getResponse();
        long created = validateResponse(operation, expected, response.getContentAsByteArray()).required("id").asLong();
        if (path.equals(SEND)) {
            var location = operation.requiredAt("/responses/202/headers/Location/schema");
            assertThat(location.required("example").asString()).matches("/api/invoices/\\d+");
            assertThat(response.getHeader("Location")).isEqualTo("/api/invoices/" + created);
        }
        return created;
    }

    private JsonNode fetch(String path, Object... parameters) throws Exception {
        var operation = document.required("paths").required(path).required("get");
        var response = mvc.perform(get(path, parameters).header(AUTHORIZATION, accounts.reader()))
                .andExpect(status().isOk()).andReturn().getResponse();
        return validateResponse(operation, 200, response.getContentAsByteArray());
    }

    private JsonNode validateResponse(JsonNode operation, int status, byte[] bytes) {
        String id = operation.required("operationId").asString();
        var media = operation.requiredAt("/responses/" + status + "/content/application~1json");
        validate(id + " (ejemplo)", media, media.required("example"));
        var result = mapper.readTree(bytes);
        validate(id + " (respuesta)", media, result);
        return result;
    }

    private void validate(String context, JsonNode media, JsonNode value) {
        // Mantener la raíz de las referencias locales #/components/schemas/... del contrato.
        ObjectNode schema = (ObjectNode) media.required("schema").deepCopy();
        schema.set("components", document.required("components"));
        assertThat(SCHEMAS.getSchema(schema).validate(value)).as(context).isEmpty();
    }
}
