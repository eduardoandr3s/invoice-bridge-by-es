# InvoiceBridge

Backend de portfolio para registrar empresas, clientes y facturas, simular la entrega a un proveedor y consultar el historial de intentos. Usa Java 21, Spring Boot 4.1.1, Spring Data JPA, Spring Security, Flyway y PostgreSQL 17.

## Arranque local

Desde la raíz del proyecto con Docker Compose, Bash y OpenSSL, genera las credenciales una vez. Conserva el archivo local para volver a usar el volumen de PostgreSQL.

```bash
if [ ! -e .env ]; then
  (umask 077
   for key in ADMIN_PASSWORD READER_PASSWORD DB_PASSWORD; do
     echo "$key=$(openssl rand -hex 24)"
   done > .env)
fi
docker compose up --build -d
docker compose logs -f api
```

Cuando aparezca `Started InvoiceBridge`, pulsa Ctrl+C para salir de los logs. La API escucha en el puerto 8080 de localhost. Para detenerla conservando los datos usa `docker compose down`.

## Demostración

Ejemplo para una base vacía. Si ya hay datos, sustituye los identificadores por los devueltos en las altas y elige otro número de factura.

```bash
source .env
api=http://127.0.0.1:8080/api
crear() {
  curl -fsS -u "admin:$ADMIN_PASSWORD" -H 'Content-Type: application/json' -d "$2" "$api/$1"
  echo
}
crear companies '{"name":"Taller Norte"}'
crear customers '{"companyId":1,"name":"Librería Sur","email":"sur@example.org"}'
crear invoices '{"customerId":1,"number":"F-001","amount":42.75}'
crear invoices/1/send '{"provider":"RECOVER"}'
curl -fsS -u "reader:$READER_PASSWORD" "$api/invoices/1"
curl -fsS -u "reader:$READER_PASSWORD" "$api/operations"
```

La factura pasa de `PENDING` a `SENT` tras dos intentos. El historial incluye las tres altas, el intento fallido y la entrega.

| Ruta bajo /api | Métodos | Función |
| --- | --- | --- |
| /companies | GET, POST | Listar y crear empresas |
| /customers | GET, POST | Listar y crear clientes de una empresa |
| /invoices | GET, POST | Listar y crear facturas por cliente |
| /invoices/{id} | GET | Consultar estado, importe e intentos acumulados |
| /invoices/{id}/send | POST | Ejecutar hasta tres intentos inmediatos |
| /operations | GET | Consultar acciones, actor, recurso y fecha |

Los importes son positivos en EUR con hasta dos decimales. El número es único por empresa. Las altas devuelven 201. Un dato inválido devuelve 400, una referencia inexistente 404 y un número duplicado o reenvío de una factura enviada 409.

El simulador admite `SUCCESS` (éxito inmediato), `RECOVER` (éxito al segundo intento) y `FAIL` (tres fallos). El POST de envío devuelve 200 con el resultado del procesamiento. Comprueba el campo `status` para saber si hubo entrega. Tras `FAILED` se puede volver a solicitar el envío. El bloqueo de fila serializa peticiones simultáneas sobre la misma factura.

## Verificación y desarrollo

- Con JDK 21, ejecuta `./mvnw test` para las pruebas rápidas de Surefire con JUnit, Mockito, ArchUnit y MockMvc sobre H2. No requieren Docker.
- Con JDK 21 y Docker en marcha, ejecuta `./mvnw verify`. Además de las pruebas rápidas, Failsafe ejecuta las clases `*IT` con Testcontainers y PostgreSQL 17. Usa puertos dinámicos y credenciales temporales, sin depender de Compose ni de un archivo `.env`.
- Con Docker, Bash, OpenSSL, curl, Python 3 y el puerto 8080 libre, ejecuta `./scripts/smoke.sh`. Crea un proyecto Compose temporal y elimina sus contenedores y volumen al salir.
- El cambio [invoice-mvp](openspec/changes/archive/2026-12-31-invoice-mvp/proposal.md) contiene la propuesta, el diseño, los requisitos y las tareas. Valida la [especificación vigente](openspec/specs/billing/spec.md) con `openspec validate billing --type spec --strict`. Para otra funcionalidad usa `openspec new change nombre-del-cambio`.

### Integración continua

El [workflow de verificación](.github/workflows/verify.yml) ejecuta `./mvnw -B verify` con Temurin 21 en cada pull request y push a `main`. Solo los pushes a `main` usan la caché Maven. El artefacto `resultados-*` conserva durante siete días un resumen por clase, sin propiedades del entorno, trazas ni mensajes de error. Para generarlo localmente usa `python3 -I scripts/test-summary.py`.

La suite comprueba la instalación limpia de Flyway, la conservación de datos desde V1, la unicidad por empresa, la reversión de intentos y la exclusión de envíos simultáneos. Cada clase inicia PostgreSQL en un contenedor nuevo. El Dockerfile ejecuta `package`, que termina antes de la fase de integración y permite construir la imagen sin acceso al motor Docker desde el contenedor.

Si falla la verificación, revisa `target/surefire-reports` y `target/failsafe-reports`. Comprueba con `docker info` que el usuario puede acceder al motor y que se pueden descargar las imágenes de PostgreSQL y Testcontainers. Si Failsafe no encuentra pruebas, revisa el sufijo `IT` de las clases bajo `src/test/java`. La ausencia de pruebas de integración provoca un fallo de la verificación.

## Alcance

Las cuentas son globales y los listados carecen de paginación. Consulta [Seguridad](SECURITY.md) antes de exponer la API. El MVP usa datos de demostración, un importe total por factura y proveedores locales simulados. Quedan fuera el desglose fiscal, los pagos y la emisión oficial.

## Arquitectura modular

InvoiceBridge se despliega como un único JAR y utiliza una base de datos. Cada módulo de negocio conserva sus controladores, DTO, servicios, entidades y repositorios en `internal`. El paquete `api` contiene exclusivamente contratos Java que consumen otros módulos. Las rutas REST siguen bajo `/api`.

| Módulo | Contrato ofrecido a otros módulos | Dependencias permitidas |
| --- | --- | --- |
| `companies` | `CompanyDirectory` comprueba la existencia de una empresa | operations |
| `customers` | `CustomerDirectory` resuelve el cliente y su empresa | companies, operations |
| `invoices` | La creación y el envío se exponen por HTTP | customers, integrations, operations |
| `integrations` | `DeliveryGateway` ejecuta un intento del proveedor indicado | Ninguna |
| `operations` | `OperationLog` registra una acción del usuario autenticado | Ninguna |

El paquete `security` configura los permisos globales y `web` traduce conflictos de integridad a HTTP 409. Los servicios abren la transacción de escritura. El registro de operaciones requiere esa misma transacción, de modo que un error al guardar el historial revierte el cambio. Un fallo simulado del proveedor sí se guarda, junto con cada intento realizado.

[ArchitectureTest](src/test/java/es/invoicebridge/ArchitectureTest.java) verifica los límites de los módulos y la ausencia de ciclos con ArchUnit. La prueba de Docker también lanza dos envíos simultáneos de una misma factura en PostgreSQL y comprueba que solo uno se registra como entregado.
