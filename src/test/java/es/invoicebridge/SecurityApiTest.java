package es.invoicebridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.TEXT_PLAIN;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "bridge.admin-password=test-admin-password",
        "bridge.reader-password=test-reader-password",
        "spring.datasource.url=jdbc:h2:mem:bridge;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@AutoConfigureMockMvc
class SecurityApiTest {
    private static final String ADMIN = "Basic " + HttpHeaders.encodeBasicAuth("admin", "test-admin-password", null);
    private static final String READER = "Basic " + HttpHeaders.encodeBasicAuth("reader", "test-reader-password", null);
    private static final String[] COMPANY = {"id", "name"};
    private static final String[] CUSTOMER = {"id", "companyId", "name", "email"};
    private static final String[] INVOICE = {"id", "companyId", "customerId", "number", "amount", "createdAt", "status", "attempts"};
    private static final String[] OPERATION = {"id", "createdAt", "actor", "action", "resourceId"};

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @ParameterizedTest
    @ValueSource(strings = {"/api/companies", "/api/customers", "/api/invoices", "/api/invoices/1/send"})
    void rejectsUnauthorizedOrNonJsonWritesBeforeBusinessValidation(String path) throws Exception {
        mvc.perform(post(path).contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(path).header(AUTHORIZATION, READER).contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(path).header(AUTHORIZATION, ADMIN).contentType(TEXT_PLAIN).content("{}"))
                .andExpect(status().isUnsupportedMediaType());
    }

    @Test
    @Transactional
    void exposesOnlyPublicFieldsAndRecordsTheAuthenticatedActorDespiteInjectedFields() throws Exception {
        long company = write("/api/companies", """
                {"name":"Demo","actor":"reader"}
                """, 201, COMPANY).get("id").asLong();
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
                """, 200, INVOICE);

        readList("/api/companies", COMPANY);
        readList("/api/customers", CUSTOMER);
        readList("/api/invoices", INVOICE);
        assertThat(read(detail).propertyNames()).containsExactlyInAnyOrder(INVOICE);
        var operations = readList("/api/operations", OPERATION);
        assertActor(operations, "CREATE_COMPANY", company);
        assertActor(operations, "CREATE_CUSTOMER", customer);
        assertActor(operations, "CREATE_INVOICE", id);
        assertActor(operations, "SEND_SUCCESS_SENT", id);
    }

    private JsonNode write(String path, String body, int expectedStatus, String[] fields) throws Exception {
        var response = mvc.perform(post(path).header(AUTHORIZATION, ADMIN)
                        .contentType(APPLICATION_JSON).content(body))
                .andExpect(status().is(expectedStatus)).andReturn().getResponse();
        var result = mapper.readTree(response.getContentAsByteArray());
        assertThat(result.propertyNames()).containsExactlyInAnyOrder(fields);
        return result;
    }

    private JsonNode read(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header(AUTHORIZATION, ADMIN)).andExpect(status().isOk());
        var response = mvc.perform(get(path).header(AUTHORIZATION, READER))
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
