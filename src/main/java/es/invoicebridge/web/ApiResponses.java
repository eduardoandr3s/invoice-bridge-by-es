package es.invoicebridge.web;

import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import java.util.Set;

final class ApiResponses {
    private ApiResponses() {}

    static void describe(Operation operation) {
        String id = operation.getOperationId();
        var responses = operation.getResponses();
        boolean create = id.startsWith("create");
        boolean send = "sendInvoice".equals(id);
        var success = responses.get(create ? "201" : send ? "202" : "200");
        success.setDescription(create ? "Registro creado" : send ? "Solicitud de envío guardada" : "Consulta completada");
        if (send) {
            success.addHeaderObject("Location", new Header().description("Detalle de la factura")
                    .schema(new StringSchema().example("/api/invoices/2")));
        }
        success.getContent().get("application/json").setExample(ApiExamples.response(id));
        responses.addApiResponse("401", new ApiResponse().description("JWT ausente, caducado o no válido")
                .addHeaderObject("WWW-Authenticate", new Header().schema(new StringSchema().example("Bearer"))));
        if (operation.getRequestBody() != null) {
            ApiExamples.request(id, operation.getRequestBody().getContent().get("application/json"));
            responses.addApiResponse("400", problem("JSON, valores o formato de petición no válidos"));
            responses.addApiResponse("403", new ApiResponse().description("Falta el permiso de escritura requerido"));
            responses.addApiResponse("415", new ApiResponse().description("Se requiere Content-Type: application/json"));
        }
        if (Set.of("getInvoice", "createCustomer", "createInvoice", "sendInvoice").contains(id)) {
            responses.addApiResponse("404", problem("Recurso inexistente o de otra empresa"));
        }
        switch (id) {
            case "getInvoice" -> responses.addApiResponse("400", problem("Identificador no válido"));
            case "createInvoice" -> {
                responses.addApiResponse("409", problem("Número de factura repetido en la empresa"));
                responses.addApiResponse("413", problem("Cuerpo superior a 256 KiB"));
            }
            case "sendInvoice" -> responses.addApiResponse("409", problem("Factura ya enviada, con un envío en curso o pendiente de conciliar con otro proveedor"));
        }
    }

    private static ApiResponse problem(String description) {
        return new ApiResponse().description(description).content(new Content()
                .addMediaType("application/problem+json", new MediaType()
                        .schema(new Schema<>().$ref("#/components/schemas/ProblemDetail"))));
    }
}
