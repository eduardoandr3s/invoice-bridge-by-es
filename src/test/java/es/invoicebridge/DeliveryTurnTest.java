package es.invoicebridge;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.DeliveryRequest;
import es.invoicebridge.integrations.api.DeliveryResult;
import es.invoicebridge.integrations.api.Provider;
import es.invoicebridge.invoices.internal.QueueDriver;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import static es.invoicebridge.integrations.api.DeliveryResult.accepted;
import static es.invoicebridge.integrations.api.DeliveryResult.unavailable;
import static es.invoicebridge.integrations.api.Provider.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Reparto de los intentos entre empresas con un solo hilo. Cada factura «A-1» pertenece a la empresa «A». */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:delivery;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "bridge.delivery.workers=0"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import({JwtIssuer.class, QueueDriver.class})
class DeliveryTurnTest {
    private final JwtIssuer.Accounts accounts = new JwtIssuer.Accounts();
    private final Map<String, Long> customers = new HashMap<>();
    private final Map<String, DeliveryResult> firstResults = new HashMap<>();
    private final List<String> attended = new ArrayList<>();

    // Comparte el contexto de DeliveryApiTest, que declara las mismas propiedades y sustituye el mismo componente.
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired QueueDriver queue;
    @MockitoBean DeliveryGateway gateway;

    @BeforeEach
    void createCompanies() throws Exception {
        jdbc.update("delete from delivery");
        jdbc.update("delete from delivery_turn");
        for (String name : List.of("A", "B", "C")) {
            long company = create("/api/companies", "{\"name\":\"" + name + "\"}");
            accounts.include(company);
            customers.put(name, create("/api/customers",
                    "{\"companyId\":" + company + ",\"name\":\"Cliente\",\"email\":\"cliente@example.org\"}"));
        }
        when(gateway.mode()).thenReturn("HTTP");
        doAnswer(call -> {
            DeliveryRequest request = call.getArgument(0);
            attended.add(request.number());
            var first = firstResults.remove(request.number());
            return first != null ? first : accepted("r-" + request.key());
        }).when(gateway).deliver(any());
    }

    @Test
    void aCompanyWithManyJobsDoesNotDelayTheNextOne() throws Exception {
        var many = IntStream.rangeClosed(1, 60).mapToObj(number -> "A-" + number).toList();
        request(SUCCESS, many.toArray(String[]::new));
        assertThat(attend(SUCCESS, 3)).containsExactly("A-1", "A-2", "A-3");
        request(SUCCESS, "B-1");
        assertThat(attend(SUCCESS, 2)).containsExactly("B-1", "A-4");
        assertThat(attend(SUCCESS, 56)).isEqualTo(many.subList(4, 60));
        assertIdle(SUCCESS);
    }

    @Test
    void companiesTakeTurnsRegardlessOfTheirPendingJobsAndArrival() throws Exception {
        establishOrder(SUCCESS, "C", "A", "B");
        request(SUCCESS, "A-1", "A-2", "A-3", "A-4", "B-1", "B-2", "C-1", "C-2", "C-3");
        assertThat(attend(SUCCESS, 9)).containsExactly(
                "C-1", "A-1", "B-1",
                "C-2", "A-2", "B-2",
                "C-3", "A-3", "A-4");
        assertIdle(SUCCESS);
    }

    @Test
    void aCompanyWithoutPreviousTurnsGoesFirst() throws Exception {
        establishOrder(SUCCESS, "C", "B");
        request(SUCCESS, "C-1", "B-1", "A-1", "A-2");
        assertThat(attend(SUCCESS, 4)).containsExactly("A-1", "C-1", "B-1", "A-2");
    }

    @Test
    void eachCompanyKeepsTheOrderInWhichItsJobsAreDue() throws Exception {
        firstResults.put("A-1", unavailable());
        request(SUCCESS, "A-1");
        attend(SUCCESS, 1);
        // El reintento de A-1 vence a los 5 s, entre los otros dos.
        queue.advance(Duration.ofSeconds(1));
        request(SUCCESS, "A-2");
        queue.advance(Duration.ofSeconds(5));
        request(SUCCESS, "A-3");
        assertThat(attend(SUCCESS, 3)).containsExactly("A-2", "A-1", "A-3");
    }

    /** El trabajo pendiente de A venció antes que los de B, pero B lleva más tiempo sin turno. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retriesAndRecoveriesWaitForTheirTurnAndConsumeIt(boolean abandoned) throws Exception {
        establishOrder(SUCCESS, "B", "A");
        request(SUCCESS, "A-1");
        if (abandoned) {
            assertThat(queue.abandon(SUCCESS)).isTrue();
        } else {
            firstResults.put("A-1", unavailable());
            attend(SUCCESS, 1);
        }
        queue.advance(Duration.ofSeconds(31));
        request(SUCCESS, "A-2", "B-1", "B-2");
        assertThat(attend(SUCCESS, 4)).containsExactly("B-1", "A-1", "B-2", "A-2");
    }

    @Test
    void returningAfterInactivityGivesNoCompensation() throws Exception {
        establishOrder(SUCCESS, "A", "B");
        request(SUCCESS, "B-1", "B-2", "B-3");
        attend(SUCCESS, 3);
        queue.advance(Duration.ofDays(30));
        request(SUCCESS, "B-4", "B-5", "B-6", "A-1", "A-2", "A-3");
        assertThat(attend(SUCCESS, 6)).containsExactly("A-1", "B-4", "A-2", "B-5", "A-3", "B-6");
    }

    @Test
    void aTurnInOneProviderDoesNotChangeThePositionInAnother() throws Exception {
        establishOrder(RECOVER, "A", "B");
        establishOrder(SUCCESS, "B", "A");
        request(RECOVER, "B-1", "A-1");
        request(SUCCESS, "A-2", "B-2");
        assertThat(attend(RECOVER, 2)).containsExactly("A-1", "B-1");
        assertThat(attend(SUCCESS, 2)).containsExactly("B-2", "A-2");
    }

    @Test
    void jobsOfAnotherModeNeitherBlockOthersNorConsumeTurns() throws Exception {
        establishOrder(SUCCESS, "A", "B");
        request(SUCCESS, "A-1", "A-2");
        when(gateway.mode()).thenReturn("LOCAL");
        request(SUCCESS, "B-1", "B-2");
        assertThat(attend(SUCCESS, 2)).containsExactly("B-1", "B-2");
        assertIdle(SUCCESS);
        request(SUCCESS, "B-3");
        jdbc.update("update delivery set gateway = 'HTTP' where next_run_at is not null");
        when(gateway.mode()).thenReturn("HTTP");
        assertThat(attend(SUCCESS, 3)).containsExactly("A-1", "B-3", "A-2");
    }

    /** Da un turno a cada empresa, de modo que el orden no dependa de sus identificadores. */
    private void establishOrder(Provider provider, String... companies) throws Exception {
        for (String company : companies) {
            String number = company + "-previa-" + provider;
            request(provider, number);
            assertThat(attend(provider, 1)).containsExactly(number);
        }
    }

    private void request(Provider provider, String... numbers) throws Exception {
        for (String number : numbers) {
            long customer = customers.get(number.substring(0, 1));
            long id = create("/api/invoices",
                    "{\"customerId\":" + customer + ",\"number\":\"" + number + "\",\"amount\":42.75}");
            write("/api/invoices/" + id + "/send", "{\"provider\":\"" + provider + "\"}", 202);
        }
    }

    /** Ejecuta los intentos siguientes y devuelve sus facturas en el orden en que se atendieron. */
    private List<String> attend(Provider provider, int attempts) {
        attended.clear();
        for (int i = 0; i < attempts; i++) {
            assertThat(queue.run(provider)).as("intento %d tras %s", i + 1, attended).isTrue();
        }
        return List.copyOf(attended);
    }

    private void assertIdle(Provider provider) {
        assertThat(queue.run(provider)).isFalse();
    }

    private long create(String path, String json) throws Exception {
        return mapper.readTree(write(path, json, 201)).get("id").asLong();
    }

    private byte[] write(String path, String json, int expected) throws Exception {
        return mvc.perform(post(path).header(AUTHORIZATION, accounts.admin()).contentType(APPLICATION_JSON).content(json))
                .andExpect(status().is(expected)).andReturn().getResponse().getContentAsByteArray();
    }
}
