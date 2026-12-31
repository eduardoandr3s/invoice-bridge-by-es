package es.invoicebridge.customers.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Clientes")
@RestController
@RequestMapping("/api/customers")
class CustomerController {
    private final CustomerService service;

    CustomerController(CustomerService service) {
        this.service = service;
    }

    @Operation(operationId = "listCustomers", summary = "Listar clientes",
            description = "READER o ADMIN. Solo se devuelven registros de las empresas visibles.")
    @GetMapping
    List<CustomerView> list() {
        return service.list();
    }

    @Schema(name = "CreateCustomer")
    record Create(@NotNull @Positive Long companyId, @NotBlank @Size(max = 150) String name,
                 @NotBlank @Email @Size(max = 254) String email) {}

    @Operation(operationId = "createCustomer", summary = "Registrar un cliente",
            description = "Requiere ADMIN en la empresa indicada.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    CustomerView create(@Valid @RequestBody Create input) {
        return service.create(input.companyId(), input.name(), input.email());
    }
}
