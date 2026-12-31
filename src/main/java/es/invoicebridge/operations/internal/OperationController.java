package es.invoicebridge.operations.internal;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Operaciones")
@RestController
@RequestMapping("/api/operations")
class OperationController {
    private final OperationService service;

    OperationController(OperationService service) {
        this.service = service;
    }

    @Operation(operationId = "listOperations", summary = "Listar operaciones",
            description = "READER o ADMIN. Solo se devuelven registros de las empresas visibles.")
    @GetMapping
    List<OperationView> list() {
        return service.list();
    }
}
