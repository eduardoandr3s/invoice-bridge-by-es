package es.invoicebridge.companies.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Empresas")
@RestController
@RequestMapping("/api/companies")
class CompanyController {
    private final CompanyService service;

    CompanyController(CompanyService service) {
        this.service = service;
    }

    @Operation(operationId = "listCompanies", summary = "Listar empresas",
            description = "READER o ADMIN. Solo se devuelven registros de las empresas visibles.")
    @GetMapping
    List<CompanyView> list() {
        return service.list();
    }

    @Schema(name = "CreateCompany")
    record Create(@NotBlank @Size(max = 150) String name) {}

    @Operation(operationId = "createCompany", summary = "Crear una empresa",
            description = "Requiere PLATFORM_ADMIN. El alta no concede acceso a los datos.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    CompanyView create(@Valid @RequestBody Create input) {
        return service.create(input.name());
    }
}
