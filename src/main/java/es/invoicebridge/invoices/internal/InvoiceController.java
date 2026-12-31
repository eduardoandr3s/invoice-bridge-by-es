package es.invoicebridge.invoices.internal;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import es.invoicebridge.integrations.api.Provider;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/invoices")
class InvoiceController {
    private final InvoiceService service;
    private final DeliveryService delivery;

    InvoiceController(InvoiceService service, DeliveryService delivery) {
        this.service = service;
        this.delivery = delivery;
    }

    @GetMapping
    List<InvoiceView> list() {
        return service.list();
    }

    static class Create {
        @JsonProperty @NotNull @Positive Long customerId;
        @JsonProperty @NotBlank @Size(max = 50) String number;
        @JsonSetter(nulls = Nulls.FAIL) @Positive @Digits(integer = 12, fraction = 2) BigDecimal amount;
        @JsonSetter(nulls = Nulls.FAIL) @Size(min = 1, max = 100) List<@NotNull @Valid InvoiceLineInput> lines;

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

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    InvoiceView create(@Valid @RequestBody Create input) {
        return service.create(input.customerId, input.number, input.amount, input.lines);
    }

    @GetMapping("/{id}")
    InvoiceDetail find(@PathVariable long id) {
        return service.find(id);
    }

    record Send(@NotNull Provider provider) {}

    @PostMapping("/{id}/send")
    InvoiceView send(@PathVariable long id, @Valid @RequestBody Send input) {
        return delivery.send(id, input.provider());
    }
}
