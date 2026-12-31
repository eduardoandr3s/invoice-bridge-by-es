package es.invoicebridge.invoices.internal;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import es.invoicebridge.integrations.api.Provider;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.net.URI;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Facturas")
@RestController
@RequestMapping("/api/invoices")
class InvoiceController {
    private final InvoiceService service;
    private final DeliveryQueue queue;

    InvoiceController(InvoiceService service, DeliveryQueue queue) {
        this.service = service;
        this.queue = queue;
    }

    @Operation(operationId = "listInvoices", summary = "Listar facturas",
            description = "READER o ADMIN. Solo se devuelven registros de las empresas visibles.")
    @GetMapping
    List<InvoiceView> list() {
        return service.list();
    }

    @Schema(name = "CreateInvoice")
    static class Create {
        @JsonProperty @NotNull @Positive Long customerId;
        @JsonProperty @NotBlank @Size(max = 50) String number;
        @JsonProperty @JsonSetter(nulls = Nulls.FAIL) @Positive @Digits(integer = 12, fraction = 2) BigDecimal amount;
        @JsonProperty @JsonSetter(nulls = Nulls.FAIL) @Size(min = 1, max = 100) List<@NotNull @Valid InvoiceLineInput> lines;

        @Schema(hidden = true)
        @AssertTrue
        public boolean isValidAmountOrLines() {
            return amount == null ? lines != null : lines == null && amount.scale() >= -11;
        }

        @JsonAnySetter
        void checkExtra(String name, Object value) {
            switch (name) {
                case "gross", "discount", "net", "tax", "total", "totals", "subtotal" ->
                        throw new IllegalArgumentException("Importe calculado por el servidor");
            }
        }
    }

    @Operation(operationId = "createInvoice", summary = "Registrar una factura",
            description = "Requiere ADMIN en la empresa del cliente. Indica amount o de 1 a 100 líneas. Máximo 256 KiB. Redondeo HALF_UP por línea.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    InvoiceView create(@Valid @RequestBody Create input) {
        return service.create(input.customerId, input.number, input.amount, input.lines);
    }

    @Operation(operationId = "getInvoice", summary = "Consultar una factura",
            description = "READER o ADMIN. Solo las facturas creadas con líneas incluyen lines y totals.")
    @GetMapping("/{id}")
    InvoiceDetail find(@PathVariable long id) {
        return service.find(id);
    }

    record Send(@NotNull Provider provider) {}

    @Operation(operationId = "sendInvoice", summary = "Solicitar el envío al proveedor simulado",
            description = "Requiere ADMIN. Devuelve 202 cuando la solicitud queda guardada. El envío continúa en segundo plano "
                    + "y su resultado se consulta en la ruta indicada por Location hasta que status sea SENT o FAILED. "
                    + "SUCCESS entrega al primer intento, RECOVER al segundo y FAIL agota tres. "
                    + "Tras FAILED se puede volver a enviar. "
                    + "Si el proveedor pudo aceptar la entrega sin confirmarla, solo se admite el mismo proveedor hasta conciliarla.")
    @PostMapping("/{id}/send")
    @ResponseStatus(HttpStatus.ACCEPTED)
    ResponseEntity<InvoiceView> send(@PathVariable long id, @Valid @RequestBody Send input) {
        var invoice = queue.enqueue(id, input.provider());
        return ResponseEntity.accepted().location(URI.create("/api/invoices/" + id)).body(invoice);
    }
}
