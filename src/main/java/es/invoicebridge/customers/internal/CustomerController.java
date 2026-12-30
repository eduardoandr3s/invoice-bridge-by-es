package es.invoicebridge.customers.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/customers")
class CustomerController {
    private final CustomerService service;

    CustomerController(CustomerService service) {
        this.service = service;
    }

    @GetMapping
    List<CustomerView> list() {
        return service.list();
    }

    record Create(@NotNull @Positive Long companyId, @NotBlank @Size(max = 150) String name,
                 @NotBlank @Email @Size(max = 254) String email) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    CustomerView create(@Valid @RequestBody Create input, Principal user) {
        return service.create(input.companyId(), input.name(), input.email(), user.getName());
    }
}
