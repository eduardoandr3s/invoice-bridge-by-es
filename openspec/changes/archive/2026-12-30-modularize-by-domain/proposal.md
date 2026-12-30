# Proposal

## Why

Hoy `BillingApi` gestiona cuatro recursos y sus transacciones, mientras `BillingModel.java` y `Repositories.java` reúnen todas las entidades y repositorios. Separar responsabilidades ahora permitirá cambiar un proveedor o la lógica de facturación sin dar a cada dominio acceso directo a la persistencia de los demás.

## What Changes

- Organizar InvoiceBridge como monolito modular con cinco módulos de negocio por paquete Java y un único despliegue.
- Dividir el controlador por recurso y trasladar las transacciones a servicios de aplicación. Mantener la seguridad como configuración transversal.
- Exponer contratos internos mínimos para resolver referencias, registrar operaciones y ejecutar intentos de entrega.
- Comprobar automáticamente las dependencias entre módulos y conservar el comportamiento observable del MVP.

## Capabilities

### New Capabilities

Ninguna. La reorganización es interna.

### Modified Capabilities

Ninguna. Se preservan los escenarios de [facturación del MVP](../2026-12-31-invoice-mvp/specs/billing/spec.md). Se declara `skip_specs: true` porque la refactorización mantiene los requisitos funcionales.

## Impact

Afecta a los paquetes de producción y pruebas bajo `es.invoicebridge`, al README y al POM para incorporar ArchUnit en pruebas. Se mantienen las rutas, los formatos JSON, los permisos, los estados HTTP, la numeración, los reintentos y el registro de operaciones. Se conserva un único JAR, la base PostgreSQL, la migración V1 y la configuración de Docker Compose.
