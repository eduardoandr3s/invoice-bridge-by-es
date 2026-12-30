package es.invoicebridge.companies.internal;

record CompanyView(Long id, String name) {
    static CompanyView from(Company company) {
        return new CompanyView(company.id, company.name);
    }
}
