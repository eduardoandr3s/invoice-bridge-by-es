package es.invoicebridge.web;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.media.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("local")
class OpenApiConfig {
    @Bean
    OpenAPI invoiceBridgeContract() {
        return new OpenAPI()
                .info(new Info().title("InvoiceBridge").version("0.1.0")
                        .description("Facturación en EUR y envío simulado. Las consultas se limitan a las empresas del sujeto."))
                .addServersItem(new Server().url("/"))
                .components(new Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"));
    }

    @Bean
    OpenApiCustomizer businessContract() {
        return api -> {
            api.getPaths().values().forEach(path -> path.readOperations().forEach(ApiResponses::describe));
            api.getComponents().addSchemas("ProblemDetail", new ObjectSchema()
                    .addProperty("type", new StringSchema().format("uri-reference"))
                    .addProperty("title", new StringSchema())
                    .addProperty("status", new IntegerSchema())
                    .addProperty("detail", new StringSchema())
                    .addProperty("instance", new StringSchema().format("uri-reference")));
            describeSchemas(api.getComponents().getSchemas());
        };
    }

    private static void describeSchemas(Map<String, Schema> schemas) {
        for (String name : List.of("CompanyView", "CustomerView", "InvoiceView", "OperationView", "Line", "Amounts")) {
            var schema = schemas.get(name);
            schema.setRequired(new ArrayList<>(schema.getProperties().keySet()));
        }
        var detail = schemas.get("InvoiceDetail");
        detail.setRequired(schemas.get("InvoiceView").getRequired());
        detail.setDependentRequired(Map.of("lines", List.of("totals"), "totals", List.of("lines")));

        var create = schemas.get("CreateInvoice");
        create.addOneOfItem(new Schema<>().addRequiredItem("amount"));
        create.addOneOfItem(new Schema<>().addRequiredItem("lines"));
        create.setAdditionalProperties(false);

        for (String name : List.of("CreateCompany", "CreateCustomer", "CreateInvoice", "InvoiceLineInput",
                "InvoiceView", "InvoiceDetail", "Line", "Amounts")) {
            Schema<?> model = schemas.get(name);
            model.getProperties().forEach(OpenApiConfig::constraints);
        }
        schemas.get("InvoiceLineInput").setAdditionalProperties(false);
        for (String name : List.of("CreateInvoice", "InvoiceView", "InvoiceDetail", "Amounts")) {
            Schema<?> model = schemas.get(name);
            model.getProperties().get("amount").setMinimum(new BigDecimal("0.01"));
            if (model.getProperties().containsKey("status")) {
                model.addProperty("status", new StringSchema()._enum(
                        List.of("PENDING", "QUEUED", "PROCESSING", "RETRY_WAIT", "SENT", "FAILED")));
            }
        }
    }

    private static void constraints(String field, Schema<?> schema) {
        switch (field) {
            case "name", "number", "email", "description" -> schema.setMinLength(1);
            case "companyId", "customerId" -> schema.setMinimum(BigDecimal.ONE);

            case "lines" -> {
                schema.setMinItems(1);
                schema.setMaxItems(100);
            }
            case "quantity" -> decimal(schema, "0.001", "999999.999", "0.001");
            case "discountPercent", "taxPercent" -> decimal(schema, "0", "100", "0.01");
            case "unitPrice", "gross", "discount", "tax", "net", "amount" ->
                    decimal(schema, "0", "999999999999.99", "0.01");
        }
    }

    private static void decimal(Schema<?> schema, String minimum, String maximum, String step) {
        schema.setMinimum(new BigDecimal(minimum));
        schema.setMaximum(new BigDecimal(maximum));
        schema.setMultipleOf(new BigDecimal(step));
    }
}
