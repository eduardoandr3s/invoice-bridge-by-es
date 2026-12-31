# Proposal

## Why

El README ofrece un ejemplo de alta y envío. Los integradores necesitan consultar todos los campos, permisos, respuestas y errores de la versión desplegada.

## What Changes

- Generar OpenAPI 3 desde Spring MVC y ofrecer Swagger UI en el perfil local.
- Verificar la correspondencia del documento con las rutas reales y conservar una referencia versionada.

## Capabilities

### New Capabilities

- `api-documentation` — Publicar el contrato OpenAPI de InvoiceBridge y permitir su exploración mediante Swagger UI en desarrollo.

### Modified Capabilities

El documento refleja las especificaciones vigentes de facturación, permisos por empresa y líneas de factura.

## Impact

Afecta a pom.xml, web, security, anotaciones de DTO y controladores, README y pruebas. Puede aplicarse sobre el MVP o después de otros cambios.
