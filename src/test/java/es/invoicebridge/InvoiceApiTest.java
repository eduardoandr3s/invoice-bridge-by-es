package es.invoicebridge;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bridge;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(JwtIssuer.class)
class InvoiceApiTest {
    private final JwtIssuer.Accounts accounts = new JwtIssuer.Accounts();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;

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
    void rollsBackFirstAttemptAndInvoiceChangesWhenSecondOperationFails() throws Exception {
        long customer = customer(company("Atomic"), "atomic");
        long id = create("/api/invoices", invoice(customer, "ATOMIC-1", "25.00"));
        jdbc.execute("alter table operation add constraint reject_recovery_log check "
                + "(action <> 'SEND_RECOVER_SENT' or resource_id <> " + id + ")");
        try {
            mvc.perform(write("/api/invoices/" + id + "/send", "{\"provider\":\"RECOVER\"}"))
                    .andExpect(status().isConflict());
            mvc.perform(get("/api/invoices/{id}", id).header(AUTHORIZATION, accounts.reader()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.attempts").value(0))
                    .andExpect(jsonPath("$.status").value("PENDING"));
            assertThat(jdbc.queryForObject(
                    "select count(*) from operation where resource_id = ? and action like 'SEND%'",
                    Long.class, id)).isZero();
        } finally {
            jdbc.execute("alter table operation drop constraint reject_recovery_log");
        }
        mvc.perform(write("/api/invoices/" + id + "/send", "{\"provider\":\"RECOVER\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attempts").value(2))
                .andExpect(jsonPath("$.status").value("SENT"));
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
        mvc.perform(write("/api/invoices/" + id + "/send", "{\"provider\":\"SUCCESS\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"));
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
        mvc.perform(write("/api/invoices/" + id + "/send", "{\"provider\":\"FAIL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.attempts").value(3));
        mvc.perform(get("/api/invoices/{id}", id).header(AUTHORIZATION, accounts.admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"));
        mvc.perform(get("/api/operations").header(AUTHORIZATION, accounts.admin()))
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
