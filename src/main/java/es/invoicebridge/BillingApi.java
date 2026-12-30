package es.invoicebridge;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.security.Principal;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ProblemDetail;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/api")
class BillingApi {
    private final Companies companies;
    private final Customers customers;
    private final Invoices invoices;
    private final Operations operations;
    private final DeliveryService delivery;

    BillingApi(Companies companies, Customers customers, Invoices invoices,
               Operations operations, DeliveryService delivery) {
        this.companies = companies;
        this.customers = customers;
        this.invoices = invoices;
        this.operations = operations;
        this.delivery = delivery;
    }

    record CompanyInput(@NotBlank @Size(max=150) String name) {}
    record CustomerInput(@NotNull @Positive Long companyId, @NotBlank @Size(max=150) String name,
                         @NotBlank @Email @Size(max=254) String email) {}
    record InvoiceInput(@NotNull @Positive Long customerId, @NotBlank @Size(max=50) String number,
                        @NotNull @Positive @Digits(integer=12, fraction=2) BigDecimal amount) {}
    record SendInput(@NotNull Provider provider) {}

    @GetMapping("/companies")
    List<Company> companies() { return companies.findAll(); }

    @GetMapping("/customers")
    List<Customer> customers() { return customers.findAll(); }

    @GetMapping("/invoices")
    List<Invoice> invoices() { return invoices.findAll(); }

    @GetMapping("/operations")
    List<Operation> operations() { return operations.findAll(); }

    @GetMapping("/invoices/{id}")
    Invoice invoice(@PathVariable long id) { return require(invoices.findById(id)); }

    @PostMapping("/companies")
    @ResponseStatus(CREATED)
    @Transactional
    public Company createCompany(@Valid @RequestBody CompanyInput input, Principal user) {
        var company = new Company();
        company.name = input.name().strip();
        return created(companies.save(company), user, "CREATE_COMPANY");
    }

    @PostMapping("/customers")
    @ResponseStatus(CREATED)
    @Transactional
    public Customer createCustomer(@Valid @RequestBody CustomerInput input, Principal user) {
        var customer = new Customer();
        customer.companyId = require(companies.findById(input.companyId())).id;
        customer.name = input.name().strip();
        customer.email = input.email();
        return created(customers.save(customer), user, "CREATE_CUSTOMER");
    }

    @PostMapping("/invoices")
    @ResponseStatus(CREATED)
    @Transactional
    public Invoice createInvoice(@Valid @RequestBody InvoiceInput input, Principal user) {
        var customer = require(customers.findById(input.customerId()));
        var invoice = new Invoice();
        invoice.companyId = customer.companyId;
        invoice.customerId = customer.id;
        invoice.number = input.number().strip();
        invoice.amount = input.amount();
        return created(invoices.save(invoice), user, "CREATE_INVOICE");
    }

    @PostMapping("/invoices/{id}/send")
    Invoice send(@PathVariable long id, @Valid @RequestBody SendInput input, Principal user) {
        return delivery.send(id, input.provider(), user.getName());
    }

    private <T extends Resource> T created(T resource, Principal user, String action) {
        operations.save(new Operation(user.getName(), action, resource.id));
        return resource;
    }

    private <T> T require(Optional<T> resource) {
        return resource.orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ProblemDetail conflict() {
        return ProblemDetail.forStatusAndDetail(CONFLICT, "Conflicto de datos. Comprueba la numeración.");
    }
}
