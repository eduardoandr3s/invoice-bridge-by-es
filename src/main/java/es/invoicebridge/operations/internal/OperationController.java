package es.invoicebridge.operations.internal;

import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/operations")
class OperationController {
    private final OperationService service;

    OperationController(OperationService service) {
        this.service = service;
    }

    @GetMapping
    List<OperationView> list() {
        return service.list();
    }
}
