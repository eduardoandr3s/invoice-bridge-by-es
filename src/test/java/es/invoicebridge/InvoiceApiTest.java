package es.invoicebridge;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "bridge.admin-password=test-admin-password",
        "bridge.reader-password=test-reader-password",
        "spring.datasource.url=jdbc:h2:mem:bridge;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@AutoConfigureMockMvc
class InvoiceApiTest {
    private static final String ADMIN = basic("admin", "test-admin-password");
    private static final String READER = basic("reader", "test-reader-password");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @Test
    void requiresCredentialsAndRestrictsReaderToQueries() throws Exception {
        mvc.perform(get("/api/invoices")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/invoices").header(AUTHORIZATION, basic("admin", "incorrect")))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/companies").header(AUTHORIZATION, READER)
                        .contentType(APPLICATION_JSON).content("{\"name\":\"Forbidden\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/invoices").header(AUTHORIZATION, READER))
                .andExpect(status().isOk());
    }

    @Test
    void rejectsBrowserFormSubmissionsEvenForAdmin() throws Exception {
        mvc.perform(post("/api/companies").header(AUTHORIZATION, ADMIN)
                        .contentType("application/x-www-form-urlencoded").content("name=Blocked"))
                .andExpect(status().isUnsupportedMediaType());
        mvc.perform(post("/api/companies").header(AUTHORIZATION, ADMIN))
                .andExpect(status().isUnsupportedMediaType());
    }

    @Test
    void sendsInvoiceAndMakesResultAvailableToReader() throws Exception {
        long customer = customer(company("North"), "north");
        long id = create("/api/invoices", invoice(customer, "N-001", "42.75"));
        mvc.perform(write("/api/invoices/" + id + "/send", "{\"provider\":\"SUCCESS\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"));
        mvc.perform(get("/api/invoices/{id}", id).header(AUTHORIZATION, READER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.number").value("N-001"))
                .andExpect(jsonPath("$.amount").value(42.75))
                .andExpect(jsonPath("$.status").value("SENT"));
        mvc.perform(get("/api/invoices").header(AUTHORIZATION, READER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].number", hasItem("N-001")));
    }

    @Test
    void persistsFailureAfterThreeAttemptsAndRecordsOperations() throws Exception {
        long customer = customer(company("South"), "south");
        long id = create("/api/invoices", invoice(customer, "S-001", "12.99"));
        mvc.perform(write("/api/invoices/" + id + "/send", "{\"provider\":\"FAIL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.attempts").value(3));
        mvc.perform(get("/api/invoices/{id}", id).header(AUTHORIZATION, ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"));
        mvc.perform(get("/api/operations").header(AUTHORIZATION, ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.resourceId == " + id +
                        " && @.action == 'SEND_FAIL_FAILED' && @.actor == 'admin')]").value(hasSize(3)));
        mvc.perform(write("/api/invoices/" + id + "/send", "{\"provider\":\"SUCCESS\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attempts").value(4))
                .andExpect(jsonPath("$.status").value("SENT"));
        mvc.perform(write("/api/invoices/" + id + "/send", "{\"provider\":\"SUCCESS\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void numbersAreUniqueWithinEachCompanyAcrossCustomers() throws Exception {
        long company = company("East");
        long first = customer(company, "east1");
        long second = customer(company, "east2");
        long third = customer(company("West"), "west");
        create("/api/invoices", invoice(first, "2026-001", "19.50"));
        mvc.perform(write("/api/invoices", invoice(second, "2026-001", "33.00")))
                .andExpect(status().isConflict());
        create("/api/invoices", invoice(third, "2026-001", "19.50"));
    }

    @Test
    void rejectsInvalidAmountsAndMissingCustomers() throws Exception {
        long customer = customer(company("Central"), "central");
        mvc.perform(write("/api/invoices", invoice(customer, "C-001", "-0.01")))
                .andExpect(status().isBadRequest());
        mvc.perform(write("/api/invoices", invoice(Long.MAX_VALUE, "C-002", "50")))
                .andExpect(status().isNotFound());
    }

    private long company(String name) throws Exception {
        return create("/api/companies", "{\"name\":\"" + name + "\"}");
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

    private static MockHttpServletRequestBuilder write(String url, String json) {
        return post(url).header(AUTHORIZATION, ADMIN).contentType(APPLICATION_JSON).content(json);
    }

    private static String basic(String user, String password) {
        return "Basic " + HttpHeaders.encodeBasicAuth(user, password, null);
    }
}
