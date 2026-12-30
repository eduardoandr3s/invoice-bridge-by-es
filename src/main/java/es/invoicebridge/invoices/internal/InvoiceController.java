package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.Provider;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.security.Principal;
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

    record Create(@NotNull @Positive Long customerId, @NotBlank @Size(max = 50) String number,
                 @NotNull @Positive @Digits(integer = 12, fraction = 2) BigDecimal amount) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    InvoiceView create(@Valid @RequestBody Create input, Principal user) {
        return service.create(input.customerId(), input.number(), input.amount(), user.getName());
    }

    @GetMapping("/{id}")
    InvoiceView find(@PathVariable long id) {
        return service.find(id);
    }

    record Send(@NotNull Provider provider) {}

    @PostMapping("/{id}/send")
    InvoiceView send(@PathVariable long id, @Valid @RequestBody Send input, Principal user) {
        return delivery.send(id, input.provider(), user.getName());
    }
}
