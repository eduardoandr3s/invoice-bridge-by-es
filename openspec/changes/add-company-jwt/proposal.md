# Proposal

## Why

Las cuentas Basic actuales comparten todos los datos. Un lector puede consultar facturas e historial de cualquier empresa y las auditorías solo identifican la cuenta compartida.

## What Changes

- **BREAKING** Sustituir HTTP Basic por tokens de acceso JWT Bearer emitidos por un proveedor OIDC.
- Autorizar por empresa y rol. Separar el alta de empresas de los permisos sobre sus datos.
- Atribuir las operaciones nuevas e históricas a la empresa correcta.

## Capabilities

### New Capabilities

- `company-access` — Autenticar identidades individuales y restringir cada consulta y escritura a las empresas autorizadas.

### Modified Capabilities

La especificación `billing` conserva la lectura autenticada y la escritura administrativa. El nuevo contrato precisa su alcance por empresa.

## Impact

Cambian SecurityConfig, las consultas JPA, OperationLog, Flyway, Compose, SECURITY.md y los clientes de prueba. Mantener las rutas de negocio y sus DTO. Conviene disponer antes de add-postgres-ci.
