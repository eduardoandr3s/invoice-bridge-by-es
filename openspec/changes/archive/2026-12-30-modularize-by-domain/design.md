# Design

## Context

`InvoiceBridge` arranca Spring Boot desde `es.invoicebridge`. Los tipos de persistencia tienen visibilidad de paquete, el controlador devuelve entidades y el simulador recibe una factura mutable. La base vincula cada factura con su cliente y empresa mediante una clave foránea compuesta. El envío bloquea la fila y registra cada intento en la misma transacción.

## Goals / Non-Goals

**Goals**

- Hacer explícito qué módulo decide cada regla y qué datos necesita de los demás.
- Mantener la compatibilidad con los consumidores y con bases ya migradas.
- Detectar ciclos y accesos indebidos al ejecutar `./mvnw verify`.

**Non-Goals**

Quedan fuera la división en servicios o proyectos Maven, cambios de autenticación, permisos por empresa, nuevos campos de factura, proveedores HTTP y entrega asíncrona.

## Decisions

### Un módulo por paquete de negocio

Mantener la clase de arranque en la raíz y agrupar el código por dominio bajo ella. Un único proceso conserva las transacciones locales y evita introducir despliegues adicionales. Los límites de paquetes se verificarán con ArchUnit en lugar de repartir la compilación entre varios artefactos Maven.

| Paquete | Responsabilidad y datos propios | Dependencias de negocio permitidas |
| --- | --- | --- |
| `companies` | Altas y consultas de empresas, tabla `company` | `operations` |
| `customers` | Clientes y pertenencia a una empresa, tabla `customer` | `companies`, `operations` |
| `invoices` | Numeración, importes, estado, bloqueo y reintentos, tabla `invoice` | `customers`, `integrations`, `operations` |
| `integrations` | Simulación de un intento con SUCCESS, FAIL o RECOVER | Ninguna |
| `operations` | Registro y consulta de acciones, tabla `operation` | Ninguna |

`security` aloja la configuración actual. `web` en la raíz agrupa el tratamiento común de errores HTTP. Ambos son paquetes técnicos sin reglas de negocio. Los controladores pertenecen a su dominio. Los servicios reciben el actor autenticado desde el controlador y nunca desde el JSON.

### Contratos entre módulos

Usar `<dominio>.api` para los contratos Java consumidos por otros dominios y `<dominio>.internal` para las implementaciones, controladores, modelos HTTP, entidades y repositorios. Crear subpaquetes solo cuando aporten una separación útil. Cada entidad declara su identificador de forma explícita para retirar la clase base `Resource` sin crear un módulo compartido.

- `companies.api` permite comprobar si existe una empresa.
- `customers.api` permite obtener una referencia inmutable con los identificadores de cliente y empresa. Facturación deriva la empresa de esa referencia. Una referencia ausente conserva el 404.
- `integrations.api` recibe el proveedor y el ordinal del intento dentro de la solicitud, los únicos datos que requiere el simulador. Devuelve el resultado del intento. Así se elimina la dependencia de `Provider` sobre la entidad `Invoice`.
- `operations.api` recibe actor, acción e identificador del recurso. Conserva los nombres de acción del MVP sin consultar al módulo de origen.

Los controladores delegan en servicios de su módulo. Las respuestas HTTP usan DTO inmutables que reproducen los campos actuales. Ningún contrato entre módulos expone entidades JPA. Las reglas de ArchUnit comprobarán la tabla de dependencias, la ausencia de ciclos, el acceso exclusivo por `api` entre dominios y la separación entre controladores y repositorios.

### Transacciones y compatibilidad

Mover `@Transactional` desde los métodos de alta a los servicios. El registro de operaciones participa en la transacción del llamador. Si falla el registro, la escritura se revierte. Mantener el tratamiento de conflictos en un `@RestControllerAdvice` común para conservar el 409 y su cuerpo.

El envío pertenece a `invoices`. Conserva el bloqueo pesimista, rechaza una factura SENT y ejecuta hasta tres intentos por solicitud. El ordinal local vuelve a uno en cada solicitud y el contador persistido es acumulativo. Cada intento registra su resultado. Un FAIL agotado confirma FAILED y sus tres operaciones. El proveedor simulado se ejecuta dentro de la transacción porque no realiza E/S externa.

## Risks / Trade-offs

- **Regresiones HTTP.** Antes de mover clases, fijar con MockMvc los campos, errores y permisos de las rutas actuales. Comparar por contenido sin depender del orden del JSON.
- **Visibilidad y descubrimiento de beans.** Mantener los paquetes bajo la raíz de Spring y ejecutar la prueba de contexto después de cada extracción. ArchUnit limita el acceso a tipos que deban ser públicos por motivos técnicos.
- **Pérdida de atomicidad.** Probar la reversión ante un fallo del registro y los envíos simultáneos sobre PostgreSQL con transacciones independientes.
- **Migración gradual.** Extraer primero operaciones y simuladores, después empresas y clientes y finalmente facturas. Durante la transición el controlador original solo conserva las rutas pendientes. Cada paso resulta reversible en código porque el esquema y los datos permanecen compatibles.
