package es.invoicebridge.customers.internal;

record CustomerView(Long id, Long companyId, String name, String email) {
    static CustomerView from(Customer customer) {
        return new CustomerView(customer.id, customer.companyId, customer.name, customer.email);
    }
}
