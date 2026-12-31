# InvoiceBridge

Backend de portfolio para registrar empresas, clientes y facturas, simular la entrega a proveedores independientes y consultar el historial de intentos. Usa Java 21, Spring Boot 4.1.1, Spring Data JPA, Spring Security, Flyway y PostgreSQL 17.

## Arranque local

Usa Docker Compose, Bash, OpenSSL, curl y Python 3 con los puertos 8080 y 8180 libres. Reserva una base vacía para la demostración. Keycloak importa tres clientes sintéticos con permisos fijos sobre la empresa 1 para `admin` y `reader`. No conectes estos clientes a datos reales.

Genera una vez los secretos que falten desde la raíz. Si vienes de Basic, conserva `DB_PASSWORD` para el volumen existente y retira las variables antiguas `ADMIN_PASSWORD` y `READER_PASSWORD`. Para probar en un proyecto separado usa `./scripts/smoke.sh`.

```bash
(
  umask 077
  for key in DB_PASSWORD PLATFORM_SECRET ADMIN_SECRET READER_SECRET \
    PROVIDER_SUCCESS_TOKEN PROVIDER_FAIL_TOKEN PROVIDER_RECOVER_TOKEN; do
    if ! grep -qs "^${key}=" .env; then
      echo "$key=$(openssl rand -hex 24)" >> .env
    fi
  done
)
docker compose up --build -d
docker compose logs -f api keycloak
```

Cuando hayan arrancado ambos servicios, sal de los registros con Ctrl+C. La API escucha en `127.0.0.1:8080` y el emisor en `127.0.0.1:8180/realms/bridge`. Usa `docker compose down` para detenerlos. Al recrear Keycloak se generan claves nuevas y hay que renovar los tokens.

## Demostración

La API acepta JWT Bearer. El script pide a Keycloak un token de cinco minutos por cliente. Ejecuta de nuevo las tres asignaciones de tokens cuando caduquen. Las llamadas siguientes suponen que la primera empresa, el primer cliente y la primera factura reciben el ID 1.

```bash
set -a
source .env
set +a
platform=$(scripts/token.sh platform)
admin=$(scripts/token.sh admin)
reader=$(scripts/token.sh reader)
api=http://127.0.0.1:8080/api
consulta() {
  local token=$1
  shift
  curl -q --noproxy '*' -fsS -H @- "$@" <<<"Authorization: Bearer $token"
  echo
}
crear() {
  consulta "${3:-$admin}" -H 'Content-Type: application/json' -d "$2" "$api/$1"
}
crear companies '{"name":"Taller Norte"}' "$platform"
crear customers '{"companyId":1,"name":"Librería Sur","email":"sur@example.org"}'
crear invoices '{"customerId":1,"number":"F-001","amount":42.75}'
crear invoices/1/send '{"provider":"RECOVER"}'
sleep 10
consulta "$reader" "$api/invoices/1"
consulta "$reader" "$api/operations"
```

El envío responde `QUEUED` y termina en segundo plano. La factura llega a `SENT` tras dos intentos separados por cinco segundos. El historial incluye las tres altas, la solicitud de envío, el intento fallido y la entrega.

| Ruta bajo /api | Métodos | Función |
| --- | --- | --- |
| /companies | GET, POST | Listar y crear empresas |
| /customers | GET, POST | Listar y crear clientes de una empresa |
| /invoices | GET, POST | Listar y crear facturas por cliente |
| /invoices/{id} | GET | Consultar estado, importe, intentos y desglose disponible |
| /invoices/{id}/send | POST | Solicitar un envío de hasta tres intentos |
| /operations | GET | Consultar acciones, actor, recurso y fecha |

Los importes son positivos en EUR con hasta dos decimales. El número es único por empresa. Las altas devuelven 201. Un dato inválido devuelve 400, una referencia inexistente 404 y un número duplicado o reenvío de una factura enviada 409.

Los proveedores simulados son `SUCCESS` (éxito inmediato), `RECOVER` (éxito al segundo intento) y `FAIL` (tres fallos).

## Envío en segundo plano

`POST /api/invoices/{id}/send` devuelve 202 cuando la solicitud queda guardada, con la factura en `QUEUED` y la ruta de consulta en `Location`. Consulta esa ruta hasta que `status` sea `SENT` o `FAILED`. Una aceptación no garantiza la entrega.

| Estado | Significado | Admite otro envío |
| --- | --- | --- |
| `PENDING` | Sin envíos completados | Sí |
| `QUEUED` | Solicitud guardada, a la espera del primer intento | No, 409 |
| `PROCESSING` | Intento en curso | No, 409 |
| `RETRY_WAIT` | Intento fallido con otro programado | No, 409 |
| `SENT` | Entregada | No, 409 |
| `FAILED` | Solicitud terminada sin confirmar la entrega | Sí |

Cada solicitud hace hasta tres intentos. El segundo espera cinco segundos y el tercero treinta. `attempts` acumula los intentos de todas las solicitudes. El historial guarda la solicitud como `QUEUE_<alias>` y cada intento como `SEND_<alias>_<resultado>`, a nombre de quien pidió el envío aunque su token ya haya caducado.

La cola está en PostgreSQL y varias instancias pueden compartirla. Cada proveedor tiene sus propios hilos, de modo que la lentitud de uno no retrasa a los demás. Dentro de un proveedor, los intentos se alternan entre las empresas con envíos pendientes y todas pesan lo mismo. Una empresa con muchos envíos no hace esperar a las demás hasta terminarlos. Cada empresa conserva su orden de llegada. Si la API se detiene durante un intento, este se repite con la misma clave cuando vence su reserva. Mantén sincronizados los relojes de las instancias.

| Propiedad | Valor predeterminado | Uso |
| --- | --- | --- |
| `bridge.delivery.lease` o `DELIVERY_LEASE` | `30s` | Duración de la reserva de un intento. Debe superar su plazo máximo |
| `bridge.delivery.retry-delays` o `DELIVERY_RETRY_DELAYS` | `5s,30s` | Esperas antes del segundo y el tercer intento |
| `bridge.delivery.workers` | `2` | Hilos por proveedor en cada instancia. Con `0` acepta solicitudes sin procesarlas. Con más de tres, amplía también las conexiones a la base |
| `bridge.delivery.poll-interval` | `1s` | Frecuencia de consulta de la cola |

### Actualizar la cola

Detén la versión anterior antes de arrancar la que reparte los turnos, que aplica la migración V6. No hace falta vaciar la cola. Al arrancar, los trabajos pendientes entran en el reparto. Para volver atrás, detenla y arranca la versión anterior, que atiende por orden de llegada.

### Actualizar desde el envío síncrono

Detén la versión anterior antes de arrancar esta, que aplica las migraciones desde V5. Un envío que quedó a medias no se reanuda solo. Repítelo al mismo proveedor cuando venza su reserva para recuperarlo con su clave original.

Para volver a la versión síncrona, bloquea la entrada de envíos, espera a que esta consulta devuelva cero y cambia de versión. No llegará a cero con `bridge.delivery.workers=0` ni si quedan trabajos de otro modo de entrega.

```bash
docker compose exec db psql -U bridge -d bridge -Atc \
  "select count(*) from delivery where next_run_at is not null"
```

## Entrega HTTP

Compose inicia tres instancias de [simulator](simulator/provider.py), una por alias, con credencial, volumen y red interna propios y sin puertos publicados. La API envía a cada una `POST /deliveries` con la cabecera `Idempotency-Key` y este documento.

```json
{"invoiceId":"0b0f9a52-4a55-4d5c-9d5e-3c1f0a3f6a10","number":"F-001","amount":42.75,"currency":"EUR"}
```

`invoiceId` es un identificador aleatorio de la entrega, distinto del ID de la API. Una aceptación devuelve 201 con `receiptId`. Repetir la clave con el mismo contenido devuelve 200 con el recibo original y cambiar el contenido devuelve 409.

| Propiedad | Valor predeterminado | Uso |
| --- | --- | --- |
| `bridge.delivery.mode` o `DELIVERY_MODE` | `local`, `http` en Compose | `local` resuelve en memoria y sirve para pruebas rápidas |
| `bridge.delivery.http.connect-timeout` | `1s` | Plazo de conexión |
| `bridge.delivery.http.response-timeout` | `3s` | Plazo adicional para recibir la respuesta completa |
| `bridge.delivery.http.max-response-size` | `64KB` | Tamaño máximo de una aceptación |
| `bridge.delivery.http.allow-plaintext` | `false`, `true` en Compose | Permite destinos sin TLS en una red aislada |
| `bridge.delivery.http.providers.<alias>.url` y `.token` | Sin valor | Destino y credencial, obligatorios para los tres alias |

Los fallos de conexión, los timeouts, 408, 429 y 5xx se reintentan. Otros 4xx y las redirecciones terminan el envío sin reintentos. Cada intento se guarda con su auditoría antes de programar el siguiente.

### Conciliar un envío incierto

Tras un timeout, una conexión cortada, un 409 del proveedor o una respuesta ilegible, el proveedor pudo aceptar la factura. El envío termina en `FAILED` y el historial muestra `SEND_<alias>_UNCERTAIN`. Vuelve a enviarla al mismo proveedor para recuperar el recibo original con la misma clave. Otro proveedor devuelve 409 hasta entonces.

Antes de cambiar `DELIVERY_MODE`, comprueba que no quedan entregas activas. Las que tienen `next_run_at` siguen en la cola y las demás esperan conciliación. Ambas solo pueden continuar en el modo en que se iniciaron.

```bash
docker compose exec db psql -U bridge -d bridge -c \
  "select id, invoice_id, provider, gateway, idempotency_key, next_run_at, lease_until from delivery where status='ACTIVE'"
```

Si el proveedor confirma que no existe recibo para una clave y no va a aceptarla, un operador puede cerrar esa entrega para permitir otro proveedor. Sustituye `<id>` por el de la entrega. La consulta no modifica envíos que sigan en la cola.

```sql
update delivery set status='FAILED', active_invoice_id=null, uncertain=false, lease_until=null
where id=<id> and status='ACTIVE' and next_run_at is null and (lease_until is null or lease_until < now());
```

## Facturas con líneas

En `POST /api/invoices` envía solo una de las dos formas de importe, `amount` o `lines`. El siguiente ejemplo continúa la demostración anterior con una segunda factura.

```bash
crear invoices '{
  "customerId":1,
  "number":"F-002",
  "lines":[
    {"description":"Servicio","quantity":2,"unitPrice":10,"discountPercent":10,"taxPercent":21},
    {"description":"Fracción","quantity":0.125,"unitPrice":0.40,"taxPercent":10}
  ]
}'
consulta "$reader" "$api/invoices/2"
```

El alta y el listado conservan el resumen con `amount` de 21,84 EUR. El detalle de esta factura añade `lines` en orden, cada una con sus datos de entrada y sus cinco importes, y el siguiente objeto `totals`.

```json
{"gross":20.05,"discount":2.00,"net":18.05,"tax":3.79,"amount":21.84}
```

El servidor redondea a céntimos con `HALF_UP` en cada paso por línea. Multiplica cantidad por precio, descuenta el porcentaje del bruto y aplica el impuesto a la base resultante. En la segunda línea, el impuesto de 0,005 EUR se redondea a 0,01 EUR. Los totales suman los importes ya redondeados. Las facturas por importe directo y las históricas conservan su detalle original.

| Campo por línea | Valores admitidos |
| --- | --- |
| `description` | De 1 a 200 caracteres tras recortar los extremos |
| `quantity` | Positiva, hasta 6 cifras enteras y 3 decimales |
| `unitPrice` | Desde cero, hasta 12 cifras enteras y 2 decimales |
| `taxPercent` | Obligatorio, de 0 a 100 con hasta 2 decimales |
| `discountPercent` | Opcional, mismo rango que el impuesto, por defecto cero |

Se admiten de 1 a 100 líneas. Enviar importes calculados, exceder 999.999.999.999,99 EUR en cualquier importe o generar un total de cero devuelve 400. El alta rechaza cuerpos mayores de 256 KiB con 413. La migración V3 añade `invoice_line`. La cabecera, las líneas y el registro de auditoría se guardan en la misma transacción.

## Identidad y permisos

Fuera de Compose, configura `OIDC_ISSUER` con el emisor exacto y `OIDC_JWKS_URI` con la URL de sus claves públicas. Consulta la [guía del servidor de recursos de Spring Security](https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html) y la [importación de realms en Keycloak](https://www.keycloak.org/server/importExport). Ejemplo de permisos dentro de un token firmado con RS256, audiencia `invoicebridge`, emisor, sujeto y caducidad obligatorios.

```json
{"roles":["PLATFORM_ADMIN"],"memberships":{"1":"ADMIN","2":"READER"}}
```

El permiso de plataforma permite crear empresas. El emisor asigna después cada membresía. En el ejemplo, el sujeto puede escribir en la empresa 1 y consultar ambas. Un token inválido devuelve 401, una escritura sin permisos en una empresa visible devuelve 403 y un recurso ajeno devuelve 404. V2 conserva las operaciones históricas sin atribución comprobable fuera de los listados y registra su recuento al migrar.

## Referencia de la API

El [contrato OpenAPI 3.1](docs/openapi.json) describe las nueve operaciones, los permisos por empresa, las dos formas de alta de facturas y el envío en segundo plano. El servidor relativo `/` evita fijar el host de desarrollo. Los ejemplos contienen datos sintéticos.

### Consultar Swagger UI

El perfil `local` sirve la interfaz de solo lectura y el JSON en la interfaz de bucle local. La configuración normal de Compose mantiene desactivada la documentación. Para explorarla sin crear datos en PostgreSQL, ejecuta desde la raíz con Java 21 y el puerto 18090 libre.

```bash
(
  export DB_URL='jdbc:h2:mem:docs;MODE=PostgreSQL'
  export DB_PASSWORD=$(openssl rand -hex 16)
  export OIDC_ISSUER=http://127.0.0.1:8180/realms/bridge
  export OIDC_JWKS_URI="$OIDC_ISSUER/protocol/openid-connect/certs"
  export SERVER_PORT=18090
  ./mvnw spring-boot:run -Dspring-boot.run.profiles=local -Dspring-boot.run.useTestClasspath=true
)
```

Abre [Swagger UI](http://127.0.0.1:18090/swagger-ui/index.html) o [el JSON generado](http://127.0.0.1:18090/v3/api-docs). Para ver la documentación no hace falta arrancar Keycloak. Las rutas `/api` siguen exigiendo JWT. La interfaz tiene desactivados el envío de peticiones, el validador externo y la persistencia de credenciales. Pulsa Ctrl+C para detener la aplicación y descartar la base en memoria.

### Actualizar el contrato

Cuando cambien las rutas o los DTO, revisa las anotaciones de los controladores y los esquemas, las respuestas y los ejemplos en `web`. Genera la referencia con el perfil local de prueba y revisa las diferencias antes de incorporar el archivo.

```bash
./mvnw -Dtest=OpenApiReferenceTest -Dopenapi.update=true test
git diff -- docs/openapi.json
./mvnw verify
```

La verificación compara el JSON con la referencia, contrasta los métodos y rutas con Spring MVC y ejecuta los ejemplos con MockMvc. También valida los cuerpos de las respuestas y ejemplos contra sus esquemas y comprueba los permisos en ambos perfiles. Consulta las [opciones de springdoc](https://springdoc.org/properties.html) para más información.

## Verificación y desarrollo

- Con JDK 21, ejecuta `./mvnw test` para las pruebas rápidas de Surefire con JUnit, Mockito, ArchUnit y MockMvc sobre H2. No requieren Docker.
- Con JDK 21 y Docker en marcha, ejecuta `./mvnw verify`. Además de las pruebas rápidas, Failsafe ejecuta las clases `*IT` con Testcontainers y PostgreSQL 17. Usa puertos dinámicos y credenciales temporales, sin depender de Compose ni de un archivo `.env`.
- Con Docker, Bash, OpenSSL, curl, Python 3 y los puertos 8080 y 8180 libres, ejecuta `./scripts/smoke.sh`. Crea un proyecto Compose temporal en modo HTTP, compara los recibos de cada simulador con los confirmados por la API, interrumpe la API durante un envío para comprobar que se recupera y elimina sus contenedores y volúmenes al salir.
- El cambio [invoice-mvp](openspec/changes/archive/2026-12-31-invoice-mvp/proposal.md) contiene la propuesta, el diseño, los requisitos y las tareas. Valida la [especificación vigente](openspec/specs/billing/spec.md) con `openspec validate billing --type spec --strict`. Para otra funcionalidad usa `openspec new change nombre-del-cambio`.

### Integración continua

El [workflow de verificación](.github/workflows/verify.yml) ejecuta `./mvnw -B verify` con Temurin 21 en cada pull request y push a `main`. Solo los pushes a `main` usan la caché Maven. El artefacto `resultados-*` conserva durante siete días un resumen por clase, sin propiedades del entorno, trazas ni mensajes de error. Para generarlo localmente usa `python3 -I scripts/test-summary.py`.

La suite comprueba la instalación limpia de Flyway, la conservación de datos desde V1, la unicidad por empresa, la reversión de intentos, la exclusión de envíos simultáneos, la cola con varios trabajadores y la entrega HTTP contra el simulador real. Cada clase inicia PostgreSQL en un contenedor nuevo. El Dockerfile ejecuta `package`, que termina antes de la fase de integración y permite construir la imagen sin acceso al motor Docker desde el contenedor.

Si falla la verificación, revisa `target/surefire-reports` y `target/failsafe-reports`. Comprueba con `docker info` que el usuario puede acceder al motor y que se pueden descargar las imágenes de PostgreSQL, Python y Testcontainers. Si Failsafe no encuentra pruebas, revisa el sufijo `IT` de las clases bajo `src/test/java`. La ausencia de pruebas de integración provoca un fallo de la verificación.

## Alcance

Los listados carecen de paginación. Consulta [Seguridad](SECURITY.md) antes de exponer la API. El proyecto usa datos de demostración y proveedores simulados. Quedan fuera las reglas fiscales específicas de cada país, los pagos y la emisión oficial.

## Arquitectura modular

InvoiceBridge se despliega como un único JAR y utiliza una base de datos. Cada módulo de negocio conserva sus controladores, DTO, servicios, entidades y repositorios en `internal`. El paquete `api` contiene exclusivamente contratos Java que consumen otros módulos. Las rutas REST siguen bajo `/api`.

| Módulo | Contrato ofrecido a otros módulos | Dependencias permitidas |
| --- | --- | --- |
| `companies` | `CompanyDirectory` comprueba la existencia de una empresa | operations, security |
| `customers` | `CustomerDirectory` resuelve el cliente y su empresa | companies, operations, security |
| `invoices` | La creación y el envío se exponen por HTTP | customers, integrations, operations, security |
| `integrations` | `DeliveryGateway` ejecuta un intento y clasifica el resultado, en memoria o por HTTP | Ninguna |
| `operations` | `OperationLog` registra una acción del usuario autenticado o de quien la autorizó antes | security |
| `security` | `CompanyAccess` resuelve el sujeto y sus permisos | Ninguna |

El paquete `security` valida JWT y resuelve las membresías y `web` traduce conflictos de integridad a HTTP 409. Los servicios abren la transacción de escritura. El registro de operaciones requiere esa misma transacción, de modo que un error al guardar el historial revierte el cambio. La solicitud de envío guarda el trabajo y un hilo en segundo plano reserva la entrega y registra cada intento en transacciones separadas de la llamada al proveedor. Los fallos del proveedor también se guardan.

[ArchitectureTest](src/test/java/es/invoicebridge/ArchitectureTest.java) verifica los límites de los módulos y la ausencia de ciclos con ArchUnit. La prueba de Docker también lanza dos envíos simultáneos de una misma factura en PostgreSQL y comprueba que solo uno se acepta y se entrega.
