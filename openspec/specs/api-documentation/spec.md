# api-documentation Specification

## Purpose
Publicar el contrato OpenAPI de InvoiceBridge y permitir su exploración mediante Swagger UI en desarrollo.

## Requirements

### Requirement: Acceso a documentación
La aplicación SHALL exponer el contrato y Swagger UI exclusivamente en el perfil local.

#### Scenario: Desarrollo
- **WHEN** se inicia el perfil local y se solicitan el JSON y la interfaz
- **THEN** el documento es OpenAPI válido y la interfaz carga ese mismo contrato

#### Scenario: Despliegue normal
- **WHEN** se consultan la UI, sus alias o el esquema fuera del perfil local incluso con credenciales válidas
- **THEN** no se sirve documentación y las rutas de negocio mantienen su autorización

### Requirement: Cobertura del contrato
El documento SHALL describir cada operación pública de negocio con autorización, petición, respuestas y ejemplos aplicables.

#### Scenario: Permisos y errores
- **WHEN** se inspeccionan las operaciones de alta y envío
- **THEN** se declaran el esquema de seguridad vigente, permisos y respuestas de éxito y error aplicables incluidos 401, 403, 404, 409 y 415 donde correspondan

#### Scenario: Cambios futuros
- **WHEN** una ruta cambia o un ejemplo deja de corresponder a su esquema
- **THEN** la verificación falla identificando la divergencia

#### Scenario: Confidencialidad
- **WHEN** se inspeccionan esquemas y ejemplos
- **THEN** no contienen tokens reales, datos personales reales, claves ni propiedades internas de persistencia
