package es.invoicebridge.companies.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/companies")
class CompanyController {
    private final CompanyService service;

    CompanyController(CompanyService service) {
        this.service = service;
    }

    @GetMapping
    List<CompanyView> list() {
        return service.list();
    }

    record Create(@NotBlank @Size(max = 150) String name) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    CompanyView create(@Valid @RequestBody Create input, Principal user) {
        return service.create(input.name(), user.getName());
    }
}
