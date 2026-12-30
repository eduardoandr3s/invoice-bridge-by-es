# Tasks

## 1. Fijar el comportamiento de referencia

- [x] 1.1 Ejecutar `./mvnw verify` con Java 21 y registrar la línea base.
- [x] 1.2 QA debe completar la cobertura de las rutas actuales con MockMvc, incluidos campos JSON, altas, listados, detalle, envíos y respuestas 400, 404 y 409.
- [x] 1.3 Seguridad debe revisar la matriz de acceso para anónimos, reader y admin, las respuestas 401, 403 y 415 y el origen autenticado del actor.

## 2. Extraer módulos sin dependencias de negocio

- [x] 2.1 Mover SecurityConfig a security y centralizar el tratamiento del conflicto de integridad en web. Verificar los permisos y el cuerpo del 409.
- [x] 2.2 Extraer operations con su entidad, repositorio, consulta y contrato de registro transaccional. Sustituir las escrituras directas del controlador y de DeliveryService.
- [x] 2.3 Extraer integrations con un contrato para un intento y pruebas de SUCCESS, FAIL y RECOVER sin dependencia de Invoice.

## 3. Separar empresas, clientes y facturas

- [x] 3.1 Extraer companies con DTO HTTP, controlador, servicio transaccional, persistencia y consulta de existencia. Ejecutar las pruebas de empresas.
- [x] 3.2 Extraer customers usando companies.api y exponer la referencia cliente-empresa. Verificar el 404 de empresa inexistente.
- [x] 3.3 Extraer invoices usando customers.api, conservar la unicidad por empresa y comprobar las referencias y los importes inválidos.
- [x] 3.4 Mover DeliveryService y sus pruebas a invoices. Verificar el bloqueo, la cuenta acumulada, el corte tras éxito y las operaciones por intento.
- [x] 3.5 Retirar los archivos agrupados BillingApi, BillingModel y Repositories y la clase Resource. Verificar el arranque con V1 intacta.

## 4. Verificar límites y compatibilidad

- [x] 4.1 Añadir ArchUnit en alcance test y comprobar dependencias permitidas, ciclos, acceso a internal, entidades en contratos y acceso de controladores a repositorios.
- [x] 4.2 QA debe comprobar que un fallo al registrar una operación revierte la escritura y que FAIL conserva tres operaciones.
- [x] 4.3 Probar dos envíos SUCCESS concurrentes sobre la misma factura pendiente en PostgreSQL. Esperar un 200, un 409 y un único intento persistido.
- [x] 4.4 Seguridad debe verificar que los DTO conservan los campos públicos, que las escrituras mantienen sus permisos y que el cliente no puede suplantar al actor.
- [x] 4.5 Documentar los módulos y sus contratos en README. Ejecutar `./mvnw verify`, `./scripts/smoke.sh` y `openspec validate modularize-by-domain --strict`.

## Verificación

La línea base del commit `083e334` pasó las 7 pruebas originales con Java 21. Antes de extraer los módulos se ejecutaron también las 15 pruebas HTTP ampliadas sobre la implementación original. Las mismas 15 pruebas pasaron tras la extracción.

El resultado final de Maven fue de 21 pruebas superadas, incluidas 4 de arquitectura. En Docker con PostgreSQL 17, RECOVER completó la entrega en dos intentos y los dos envíos SUCCESS concurrentes devolvieron 200 y 409 con un único intento persistido.
