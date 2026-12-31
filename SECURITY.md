# Seguridad de InvoiceBridge

## Identidad y confianza

La API recibe un token de acceso en la cabecera `Authorization: Bearer <JWT>` de cada petición. No crea sesiones ni acepta Basic o credenciales por URL. Usa HTTPS en todos los enlaces fuera de la demostración local. Un tercero que obtenga el token puede reutilizarlo hasta que caduque. Consulta las [precauciones de uso de Bearer](https://www.rfc-editor.org/rfc/rfc6750.html#section-5).

Configura `bridge.issuer` con el emisor exacto y `bridge.jwk-set-uri` con el conjunto de claves públicas de ese mismo emisor. Protege la configuración de ambos valores. Sustituir las claves permitiría suplantar identidades. El servidor de recursos valida la firma RS256, el emisor, la audiencia `invoicebridge`, el sujeto `sub`, la caducidad `exp` y el inicio de vigencia `nbf` cuando existe. Reserva esta audiencia para tokens de acceso de la API. Evita que tokens de identidad u otros clientes puedan satisfacer las mismas reglas de validación, según las [recomendaciones para JWT](https://www.rfc-editor.org/rfc/rfc8725.html#section-3.12).

Los identificadores de empresa son cadenas decimales positivas sin ceros iniciales. El sujeto admite hasta 255 caracteres y debe tener contenido visible sin caracteres de control. Solo administradores de confianza del proveedor de identidad deben poder modificar los roles, las membresías o los atributos que alimentan esos permisos. Usa sujetos estables, opacos y únicos. Asigna cada membresía tras verificar el ID de la empresa creada.

## Acceso efectivo

| Permiso del token | Alcance |
| --- | --- |
| `roles` incluye `PLATFORM_ADMIN` | Alta de empresas. El alta no otorga acceso posterior a sus datos. |
| `memberships` contiene `"7": "READER"` | Lectura de la empresa 7, sus clientes, facturas e historial. |
| `memberships` contiene `"7": "ADMIN"` | Lectura, alta de clientes y facturas y envío en la empresa 7. |
| Sin membresías | Listados vacíos. |

Una petición sin autenticación válida devuelve 401. Una escritura sin el permiso necesario sobre una empresa visible o un alta sin permiso de plataforma devuelve 403. Para peticiones válidas, los recursos de empresas ajenas reciben el mismo 404 que los inexistentes. La autorización del envío precede a la comprobación de estado y al alta del trabajo en la cola. Las escrituras requieren `application/json` y otros formatos devuelven 415. Revisa CSRF y CORS antes de añadir autenticación mediante cookies o acceso desde otros orígenes.

La empresa de una factura se obtiene del cliente autorizado. La auditoría toma el actor de `sub` y la empresa del recurso. Los intentos de envío se atribuyen a quien los solicitó. Los lectores de la empresa pueden consultar esos identificadores. En la migración desde V1 se conserva el actor original y se resuelve cada referencia según su acción, ya que el mismo ID puede existir en varias tablas. Las operaciones sin atribución fiable quedan fuera de los listados. Para cuantificarlas tras la migración, ejecuta esta consulta con acceso restringido.

```sql
SELECT count(*) FROM operation WHERE company_id IS NULL;
```

## Desglose de facturas

El alta con líneas exige permiso `ADMIN` sobre la empresa del cliente. El detalle comprueba primero que la factura sea visible para el sujeto. Solo entonces consulta las líneas de esa factura. Quien tenga permiso de lectura verá también las descripciones, precios y descuentos. Mantén esos datos fuera de los listados, la auditoría y los registros de diagnóstico.

El servidor acepta de 1 a 100 líneas y rechaza los importes calculados que envíe el cliente. Calcula y suma los importes por línea antes de guardar la factura. Los precios y porcentajes proceden del administrador de la empresa. La validación aritmética no certifica que correspondan a una tarifa acordada o a una norma fiscal. La modalidad histórica de alta por importe sigue confiando en el total indicado por ese administrador.

El alta de facturas limita el cuerpo a 256 KiB antes de deserializar el JSON, incluso si se omite `Content-Length`. Este límite es independiente del máximo de 100 líneas. Configura también límites de concurrencia y tiempos de lectura en la entrada HTTP para acotar el coste de las peticiones simultáneas o lentas.

Trata las descripciones como texto libre. Evita incluir secretos o datos personales innecesarios y aplica la codificación adecuada al mostrarlas en HTML o exportarlas a hojas de cálculo.

## Documentación de la API

El perfil `local` permite consultar el contrato y Swagger UI sin credenciales en la interfaz de bucle local. Las rutas de negocio bajo `/api` siguen exigiendo JWT y los permisos de cada operación. La interfaz sirve para consultar el contrato y tiene desactivados el envío de operaciones y la persistencia de credenciales. Evita introducir tokens en ella.

Fuera de `local`, el documento, la configuración, los alias y los recursos de Swagger UI permanecen inaccesibles incluso con permisos de administración. Conserva este perfil desactivado en servidores compartidos. Otros procesos del mismo equipo pueden acceder al puerto local y una redirección de puertos o un proxy podría exponerlo a terceros.

La referencia `docs/openapi.json` forma parte del repositorio. Revisa sus cambios antes de publicarlos. Usa ejemplos sintéticos y excluye identificadores reales de clientes, credenciales, servidores privados y campos internos de persistencia.

## Cola de envíos

Los permisos sobre la empresa se comprueban al aceptar la solicitud. Un lector recibe 403 y una identidad ajena a la empresa 404, sin trabajo, auditoría ni llamada al proveedor. El motivo de un 409 puede nombrar el proveedor y el modo pendientes y solo lo recibe quien administra la empresa.

Los trabajadores actúan sin usuario autenticado. Cada intento usa la empresa y el sujeto guardados con la solicitud, aunque el token haya caducado. Se guarda el sujeto, nunca el JWT. La base rechaza un trabajo sin sujeto, sin empresa o con una empresa distinta de la de la factura. `OperationLog` admite un actor explícito para este caso. No uses esa variante al atender peticiones.

Una reserva vencida repite la llamada con la misma clave sin intervención. La ausencia de duplicados depende de que el proveedor respete esa clave.

Los intentos de cada proveedor se alternan entre las empresas con envíos pendientes. La primera solicitud de una empresa a un proveedor la sitúa delante. Ninguna otra, aceptada o rechazada, cambia su posición, que solo se mueve al reservar un intento. La API no muestra los turnos.

## Entrega por HTTP

Con `bridge.delivery.mode=http` el cliente solo elige un alias. El destino y la credencial de cada alias se fijan en la configuración del servidor.

Cada petición lleva la credencial del alias, la clave de idempotencia, un identificador aleatorio, el número de factura, el importe y la moneda. No incluye el JWT, el ID interno ni datos del cliente. El número es texto libre y llega a cada proveedor que se use, por lo que permite relacionar la factura entre ellos. Evita incluir en él datos personales.

El adaptador no sigue redirecciones ni usa proxies. Cada intento tiene un plazo total que incluye la lectura del cuerpo. Solo se leen las respuestas 200 y 201, hasta 64 KiB con el valor predeterminado. El recibo admite de 1 a 100 letras ASCII, dígitos, guiones y guiones bajos. El resto del contenido remoto se descarta. Los registros de la entrega contienen el alias, el intento, el resultado y el código HTTP o el tipo de error. Los de la cola añaden el ID interno de la entrega cuando se descarta un resultado tardío.

El modo HTTP no arranca si falta un destino o una credencial, si la URL incluye usuario, consulta o fragmento, o si usa HTTP sin `allow-plaintext`. Los errores identifican el alias sin repetir la URL ni la credencial. Asigna una credencial distinta a cada alias y reinicia la aplicación para cambiarla. Con HTTPS, la identidad del proveedor se comprueba con las autoridades de confianza de la JVM. `allow-plaintext` afecta a todos los alias y expone la credencial y la factura a quien observe la red. Resérvalo para redes aisladas.

La API confía en la respuesta del proveedor. Un recibo con formato válido marca la factura como enviada. Un fallo de conexión, una redirección, un 4xx distinto de 409 o un 503 se interpretan como falta de aceptación y permiten elegir otro proveedor, de modo que un proveedor que acepte y responda con error puede provocar una entrega doble. Tras un timeout, una conexión cortada, un 409, otro 5xx o una respuesta 2xx sin recibo válido, la entrega queda incierta y solo admite el mismo proveedor y modo.

La corrección manual de una entrega incierta, descrita en el README, actúa directamente sobre la base y no puede cerrar un trabajo que siga en la cola. Queda fuera de los permisos y del historial de la API. Restríngela a operadores autorizados, confirma antes con el proveedor que no existe recibo para la clave y deja constancia por separado.

## Límites de la demostración

En Compose, el emisor es `http://127.0.0.1:8180/realms/bridge` y la API obtiene las claves por la red interna. El tráfico HTTP sin cifrar exige confiar en el host y los contenedores de esa red. Los clientes `platform`, `admin` y `reader` usan `client_credentials`. El sujeto identifica la cuenta de servicio. Quienes compartan su secreto tendrán el mismo actor en la auditoría. Keycloak no tiene volumen persistente en esta configuración. Al recrearlo, las claves y los sujetos pueden cambiar. Para usuarios reales usa identidades individuales y un emisor persistente.

Los dos últimos clientes tienen acceso preasignado a la empresa 1. Usa una base de demostración aislada y vacía. Con un volumen reutilizado podrían acceder a datos preexistentes y una empresa nueva podría tener otro ID. No asignes permisos sobre IDs futuros fuera de este ejemplo.

Los proveedores simulados reciben HTTP sin cifrar. Cada uno comparte con la API una red interna propia sin puertos publicados. Cada uno exige su propia credencial y se ejecuta sin root, sin capacidades de Linux y con el sistema de archivos de solo lectura, salvo el volumen de recibos. El simulador sirve para pruebas y no sustituye la validación de un proveedor real.

## Riesgos pendientes y operación

- Usa el emisor local solo con datos sintéticos en un entorno aislado. Mantén secretos y tokens fuera de Git, informes y capturas. Protege `.env` con permisos 600 y revisa su origen antes de ejecutar `source .env`, que interpreta su contenido como código de shell. Los usuarios con acceso a Docker pueden leer las variables de los contenedores. Excluye localhost de cualquier proxy y evita imprimir la salida de `scripts/token.sh`. No habilites trazas de cabeceras, cuerpos, parámetros SQL ni `set -x` en los scripts. La propiedad `jdk.httpclient.HttpClient.log` puede escribir las credenciales de los proveedores. Revisa también los registros de proxies y del proveedor.
- Los permisos se evalúan con la información del token. Revocar una membresía puede tardar hasta su vencimiento en surtir efecto y no detiene los envíos ya aceptados, que la API no permite cancelar. Usa tokens breves, por ejemplo de cinco minutos, y sincroniza los relojes. Prueba la rotación de claves con solapamiento y supervisa la disponibilidad del emisor.
- Los filtros de empresa se aplican en la aplicación. El acceso directo a la base, las copias de seguridad y las consultas nuevas requieren controles propios. Restringe las cuentas de base de datos y comprueba el aislamiento de cada nueva ruta con dos empresas.
- Antes de usar datos reales, aplica límites de peticiones y tamaño de cabeceras, restringe los intentos de autenticación en el proveedor y define la retención del historial.
- El modo de entrega predeterminado es `local`. Marca facturas como enviadas sin contactar con ningún proveedor. Comprueba `DELIVERY_MODE` antes de desplegar.
- La cola no limita los trabajos por empresa. El exceso retrasa sobre todo a quien lo genera, aunque ocupa espacio en la base. Todas las empresas pesan lo mismo y quien administre varias obtiene un turno por cada una. Con los valores predeterminados, un proveedor que agota los plazos admite unos 30 intentos por minuto en cada instancia, a repartir entre las empresas activas. Limita las solicitudes en la entrada HTTP y supervisa los trabajos pendientes.
- La espera de un envío permite estimar cuántas empresas usan a la vez ese proveedor, no cuáles ni cuántos envíos tienen.
- Un trabajo sin fila en `delivery_turn` no se atiende ni deja errores en los registros. Ocurre si la versión sin reparto acepta envíos con la nueva ya en marcha. Cada instancia con hilos de cola crea las que falten al arrancar y cada minuto.
- Una transacción detenida después de avanzar un turno lo retiene hasta que se cierra su conexión. Mientras tanto, los envíos de esa empresa a ese proveedor ceden ante los de las demás, aunque se siguen aceptando. Configura `idle_in_transaction_session_timeout` en PostgreSQL para cerrarla.
- Recuperar una reserva no cuenta como intento. Si el resultado nunca se puede guardar o el proceso cae en cada llamada, esta se repite al vencer cada reserva, sin límite. Vigila las facturas que permanezcan en `PROCESSING`.
- Un trabajo cuya factura no se encuentre en su empresa detendría la cola de su proveedor. Las restricciones de V5 lo impiden. Mantenlas activas al restaurar copias o corregir datos.
- Cada hilo de la cola ocupa una conexión a la base al reservar y al registrar. Con más de tres hilos por proveedor pueden agotar las diez conexiones predeterminadas y retrasar las peticiones. Ajusta ambos valores a la vez.
- Si se corta una conexión a la base durante una transacción, los registros incluyen el texto de la consulta SQL sin sus valores. Si la base no está disponible, muestran su dirección. Mientras la cola no se pueda leer por otro error, cada hilo escribe un mensaje por segundo. Restringe el acceso a los registros y limita su tamaño.
- Un proveedor hostil puede dejar conexiones abiertas en la API si responde con cabeceras excesivas. Se reprodujo con el cliente HTTP de Java 21.0.12.1. Supervisa los descriptores abiertos y conecta solo proveedores de confianza.
