package es.invoicebridge;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.DeliveryRequest;
import es.invoicebridge.integrations.api.DeliveryResult;
import es.invoicebridge.integrations.api.Provider;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

import static es.invoicebridge.integrations.api.DeliveryResult.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Reserva y conciliación con un proveedor que devuelve los resultados indicados en cada prueba. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:delivery;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(JwtIssuer.class)
class DeliveryApiTest {
    private final JwtIssuer.Accounts accounts = new JwtIssuer.Accounts();
    private final List<DeliveryRequest> calls = new ArrayList<>();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean DeliveryGateway gateway;
    private long id;

    @BeforeEach
    void createInvoice() throws Exception {
        long company = create("/api/companies", "{\"name\":\"Entrega\"}");
        accounts.include(company);
        long customer = create("/api/customers",
                "{\"companyId\":" + company + ",\"name\":\"Cliente\",\"email\":\"cliente@example.org\"}");
        id = create("/api/invoices", "{\"customerId\":" + customer + ",\"number\":\"F-1\",\"amount\":42.75}");
        when(gateway.mode()).thenReturn("HTTP");
    }

    @Test
    void keepsTheDeliveryUncertainUntilTheSameProviderReturnsAReceipt() throws Exception {
        answer(noResponse(), unavailable(), unavailable());
        expect(Provider.SUCCESS, "FAILED", 3);
        assertThat(actions()).containsExactly("SEND_SUCCESS_UNCERTAIN", "SEND_SUCCESS_FAILED", "SEND_SUCCESS_FAILED");
        assertPending(Provider.SUCCESS);

        // Los rechazos posteriores no demuestran que el primer intento quedara sin aceptar.
        answer(rejected());
        expect(Provider.SUCCESS, "FAILED", 4);
        assertPending(Provider.SUCCESS);

        answer(accepted("r-1"));
        expect(Provider.SUCCESS, "SENT", 5);
        assertThat(calls).extracting(DeliveryRequest::key).containsOnly(calls.getFirst().key());
        assertThat(delivery()).containsEntry("status", "SENT").containsEntry("receipt_id", "r-1")
                .containsEntry("uncertain", false).containsEntry("active_invoice_id", null);
        answer();
        send(Provider.SUCCESS).andExpect(status().isConflict());
        assertInvoice("SENT", 5);
    }

    @Test
    void keepsAnUnreadableAcceptanceForReconciliation() throws Exception {
        answer(unreadable());
        expect(Provider.SUCCESS, "FAILED", 1);
        assertThat(actions()).containsExactly("SEND_SUCCESS_UNCERTAIN");
        assertPending(Provider.SUCCESS);
    }

    @Test
    void rejectsAnotherRequestWhileTheReservationIsInForce() throws Exception {
        during(() -> {
            assertInvoice("PENDING", 0);
            for (var provider : Provider.values()) {
                send(provider).andExpect(status().isConflict())
                        .andExpect(jsonPath("$.detail").value("Envío en curso"));
            }
            return accepted("r-1");
        });
        expect(Provider.SUCCESS, "SENT", 1);
        assertThat(calls).hasSize(1);
        assertThat(actions()).containsExactly("SEND_SUCCESS_SENT");
    }

    @Test
    void renewsTheReservationWithEachRecordedAttempt() throws Exception {
        var expirations = new ArrayList<OffsetDateTime>();
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            expirations.add((OffsetDateTime) delivery().get("lease_until"));
            // Deja la reserva a punto de caducar. El registro del intento debe ampliarla.
            jdbc.update("update delivery set lease_until = ? where invoice_id = ?", OffsetDateTime.now().plusSeconds(1), id);
            return unavailable();
        }).when(gateway).deliver(any());
        expect(Provider.FAIL, "FAILED", 3);
        assertThat(expirations).hasSize(3)
                .allSatisfy(until -> assertThat(until).isAfter(OffsetDateTime.now().plusSeconds(20)));
        assertThat(delivery()).containsEntry("status", "FAILED").containsEntry("lease_until", null)
                .containsEntry("active_invoice_id", null).containsEntry("receipt_id", null);
    }

    @Test
    void recoversAnExpiredReservationWithItsOriginalKey() throws Exception {
        // Una excepción inesperada equivale a que el proceso caiga durante la llamada.
        doThrow(new IllegalStateException("caída simulada")).when(gateway).deliver(any());
        assertThatThrownBy(() -> send(Provider.SUCCESS)).hasRootCauseMessage("caída simulada");
        var abandoned = delivery();
        assertInvoice("PENDING", 0);
        answer();
        send(Provider.SUCCESS).andExpect(status().isConflict());

        expire();
        send(Provider.RECOVER).andExpect(status().isConflict());
        answer(unavailable(), accepted("r-1"));
        expect(Provider.SUCCESS, "SENT", 2);
        assertThat(calls).extracting(DeliveryRequest::key).containsOnly((UUID) abandoned.get("idempotency_key"));
        assertThat(calls).extracting(DeliveryRequest::invoiceReference)
                .containsOnly((UUID) abandoned.get("invoice_reference"));
    }

    @Test
    void ignoresALateConfirmationAfterAnotherRequestTookOver() throws Exception {
        during(() -> {
            expire();
            answer(rejected());
            expect(Provider.SUCCESS, "FAILED", 1);
            return accepted("tarde");
        });
        send(Provider.SUCCESS).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("La reserva del envío ha caducado. Consulta la factura."));
        assertInvoice("FAILED", 1);
        assertThat(actions()).containsExactly("SEND_SUCCESS_FAILED");
        // La primera solicitud pudo entregar la factura, por lo que el rechazo de la segunda no la libera.
        assertPending(Provider.SUCCESS);
    }

    @Test
    void ignoresALateFailureAfterAnotherRequestConfirmedTheDelivery() throws Exception {
        during(() -> {
            expire();
            answer(accepted("r-1"));
            expect(Provider.SUCCESS, "SENT", 1);
            return noResponse();
        });
        send(Provider.SUCCESS).andExpect(status().isConflict());
        assertInvoice("SENT", 1);
        assertThat(actions()).containsExactly("SEND_SUCCESS_SENT");
        assertThat(delivery()).containsEntry("status", "SENT").containsEntry("receipt_id", "r-1");
    }

    @Test
    void refusesToReconcileInADifferentMode() throws Exception {
        answer(noResponse(), noResponse(), noResponse());
        expect(Provider.SUCCESS, "FAILED", 3);
        when(gateway.mode()).thenReturn("LOCAL");
        answer();
        send(Provider.SUCCESS).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Envío pendiente de conciliar con SUCCESS en modo HTTP"));
        assertInvoice("FAILED", 3);
        assertThat(delivery()).containsEntry("gateway", "HTTP").containsEntry("status", "ACTIVE");
        when(gateway.mode()).thenReturn("HTTP");
        answer(accepted("r-1"));
        expect(Provider.SUCCESS, "SENT", 4);
    }

    @Test
    void reusesTheKeyOfAFailedDeliveryAndAllowsAnotherModeAndProvider() throws Exception {
        answer(rejected());
        expect(Provider.SUCCESS, "FAILED", 1);
        answer(unavailable(), unavailable(), unavailable());
        expect(Provider.RECOVER, "FAILED", 4);
        when(gateway.mode()).thenReturn("LOCAL");
        answer(accepted("r-1"));
        expect(Provider.SUCCESS, "SENT", 5);

        var first = calls.getFirst();
        var other = calls.get(1);
        var last = calls.getLast();
        assertThat(last).isEqualTo(first);
        assertThat(other.key()).isNotEqualTo(first.key());
        assertThat(other.invoiceReference()).isNotEqualTo(first.invoiceReference()).isNotEqualTo(other.key());
        assertThat(jdbc.queryForList("select provider || ' ' || gateway || ' ' || status from delivery "
                + "where invoice_id = ? order by id", String.class, id))
                .containsExactly("SUCCESS LOCAL SENT", "RECOVER HTTP FAILED");
    }

    @Test
    void sendsToAnotherProviderAfterThreeClearFailures() throws Exception {
        answer(unavailable(), unavailable(), unavailable());
        expect(Provider.FAIL, "FAILED", 3);
        answer(accepted("r-1"));
        expect(Provider.SUCCESS, "SENT", 4);
        assertThat(actions()).containsExactly("SEND_FAIL_FAILED", "SEND_FAIL_FAILED", "SEND_FAIL_FAILED",
                "SEND_SUCCESS_SENT");
    }

    @Test
    void rejectsUrlsAsProviderWithoutReservingTheInvoice() throws Exception {
        answer();
        for (String input : List.of("\"http://127.0.0.1:9/deliveries\"", "\"\"", "null")) {
            mvc.perform(post("/api/invoices/{id}/send", id).header(AUTHORIZATION, accounts.admin())
                    .contentType(APPLICATION_JSON).content("{\"provider\":" + input + "}")).andExpect(status().isBadRequest());
        }
        assertInvoice("PENDING", 0);
        assertThat(jdbc.queryForObject("select count(*) from delivery where invoice_id = ?", Long.class, id)).isZero();
    }

    /** Una entrega sin conciliar rechaza otros proveedores sin llamarlos ni alterar los registros. */
    private void assertPending(Provider provider) throws Exception {
        var before = delivery();
        var invoice = invoice();
        var actions = actions();
        assertThat(before).containsEntry("status", "ACTIVE").containsEntry("uncertain", true)
                .containsEntry("lease_until", null).containsEntry("receipt_id", null);
        answer();
        for (var other : Provider.values()) {
            if (other != provider) {
                send(other).andExpect(status().isConflict()).andExpect(jsonPath("$.detail")
                        .value("Envío pendiente de conciliar con " + provider + " en modo HTTP"));
            }
        }
        assertThat(delivery()).isEqualTo(before);
        assertThat(invoice()).isEqualTo(invoice);
        assertThat(actions()).isEqualTo(actions);
    }

    /** Prepara los resultados de los próximos intentos. Cualquier otra llamada hace fallar la prueba. */
    private void answer(DeliveryResult... results) {
        var pending = new ArrayList<>(Arrays.asList(results));
        doAnswer(call -> {
            assertThat(pending).as("llamadas previstas al proveedor").isNotEmpty();
            calls.add(call.getArgument(0));
            return pending.removeFirst();
        }).when(gateway).deliver(any());
    }

    private interface Interruption {
        DeliveryResult run() throws Exception;
    }

    /** Ejecuta otras solicitudes, en su propio hilo, mientras la primera espera al proveedor. */
    private void during(Interruption action) {
        doAnswer(call -> {
            calls.add(call.getArgument(0));
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return action.run();
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            }).get(20, TimeUnit.SECONDS);
        }).when(gateway).deliver(any());
    }

    private void expire() {
        assertThat(jdbc.update("update delivery set lease_until = ? where invoice_id = ? and lease_until is not null",
                OffsetDateTime.now().minusSeconds(1), id)).isEqualTo(1);
    }

    private ResultActions send(Provider provider) throws Exception {
        return mvc.perform(post("/api/invoices/{id}/send", id).header(AUTHORIZATION, accounts.admin())
                .contentType(APPLICATION_JSON).content("{\"provider\":\"" + provider + "\"}"));
    }

    private void expect(Provider provider, String status, int attempts) throws Exception {
        send(provider).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(status)).andExpect(jsonPath("$.attempts").value(attempts));
        assertInvoice(status, attempts);
    }

    private void assertInvoice(String status, int attempts) {
        assertThat(invoice()).containsEntry("status", status).containsEntry("attempts", attempts);
    }

    private Map<String, Object> invoice() {
        return jdbc.queryForMap("select status, attempts from invoice where id = ?", id);
    }

    private Map<String, Object> delivery() {
        return jdbc.queryForMap("select * from delivery where invoice_id = ?", id);
    }

    private List<String> actions() {
        return jdbc.queryForList("select action from operation where resource_id = ? and action like 'SEND%' order by id",
                String.class, id);
    }

    private long create(String url, String json) throws Exception {
        var response = mvc.perform(post(url).header(AUTHORIZATION, accounts.admin())
                        .contentType(APPLICATION_JSON).content(json))
                .andExpect(status().isCreated()).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray()).get("id").asLong();
    }
}
