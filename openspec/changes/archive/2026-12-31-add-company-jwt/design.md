# Design

## Context

Las facturas y clientes ya guardan company_id. La tabla operation de V1 solo contiene actor, acción y resource_id. Los identificadores se generan por tabla.

## Goals / Non-Goals

**Objetivo.** Aplicar aislamiento por empresa desde la consulta hasta la auditoría.

**Fuera de alcance.** Registro de usuarios, emisión propia de JWT, gestión de contraseñas y administración de membresías en InvoiceBridge.

## Decisions

### Emisor y validación

Usar Spring Security Resource Server con un único emisor, audiencia invoicebridge, algoritmo permitido configurado y claves públicas del emisor. Exigir sub, exp, iss y aud y respetar nbf. No aceptar Basic ni tokens por URL. Proponer Keycloak en el perfil local con identidades sintéticas y credenciales generadas. Ver [RFC 8725](https://www.rfc-editor.org/rfc/rfc8725.html).

### Permisos efectivos

El emisor proporciona memberships como mapa de ID de empresa a READER o ADMIN. PLATFORM_ADMIN permite POST /api/companies y por sí solo no da acceso a datos. Asignar la membresía en el emisor tras el alta. Un lector consulta y un administrador también escribe en su empresa. Derivar la empresa del recurso o del cliente al crear la factura. Filtrar en SQL antes de bloquear o devolver filas. Los listados sin membresías quedan vacíos.

### Frontera modular

Introducir un contrato pequeño de acceso en security.api para consultar sujeto y ámbitos autorizados. Actualizar explícitamente ArchitectureTest sin permitir importar security.internal. Conservar los controles de contenido JSON. Transportar el sub validado como actor y la empresa resuelta hasta OperationLog.

### Migración

Añadir company_id e índice a operation en una nueva versión de Flyway. Resolver CREATE_COMPANY directamente, CREATE_CUSTOMER desde customer y CREATE_INVOICE y SEND_* desde invoice. Excluir registros sin atribución comprobable y reportar su recuento. Exigir empresa en altas nuevas. Mantener el historial original sin reescribir actores.

## Risks / Trade-offs

Los permisos pueden quedar obsoletos hasta expirar el token. Proponer tokens de cinco minutos. Preparar clientes y emisor antes del corte, probar con dos empresas y evitar volver a habilitar cuentas globales como vía de recuperación.

### Contrato elegido

Validar RS256 con JWKS, sin tolerancia temporal. Las claves de memberships son enteros positivos en decimal canónico. La lista roles puede contener PLATFORM_ADMIN. La ausencia de ambos claims equivale a cero permisos. Rechazar formatos inválidos con 401. Solo bloquear facturas administrables y, si falta el resultado, distinguir lectura de ausencia mediante una consulta limitada a las empresas visibles.

En Compose, importar un realm efímero de Keycloak con tres clientes de prueba de cinco minutos mediante client_credentials. Reservar la empresa 1 para los datos sintéticos. Fuera de la demo las membresías se conceden tras el alta. Conservar operaciones históricas sin empresa verificable con valor nulo y añadir en PostgreSQL una restricción que se aplica a nuevas escrituras.
