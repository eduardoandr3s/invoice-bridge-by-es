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

Una petición sin autenticación válida devuelve 401. Una escritura sin el permiso necesario sobre una empresa visible o un alta sin permiso de plataforma devuelve 403. Para peticiones válidas, los recursos de empresas ajenas reciben el mismo 404 que los inexistentes. La autorización del envío precede a la comprobación de estado y al registro de intentos. Las escrituras requieren `application/json` y otros formatos devuelven 415. Revisa CSRF y CORS antes de añadir autenticación mediante cookies o acceso desde otros orígenes.

La empresa de una factura se obtiene del cliente autorizado. La auditoría toma el actor de `sub` y la empresa del recurso. Los lectores de la empresa pueden consultar esos identificadores. En la migración desde V1 se conserva el actor original y se resuelve cada referencia según su acción, ya que el mismo ID puede existir en varias tablas. Las operaciones sin atribución fiable quedan fuera de los listados. Para cuantificarlas tras la migración, ejecuta esta consulta con acceso restringido.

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

## Límites de la demostración

En Compose, el emisor es `http://127.0.0.1:8180/realms/bridge` y la API obtiene las claves por la red interna. El tráfico HTTP sin cifrar exige confiar en el host y los contenedores de esa red. Los clientes `platform`, `admin` y `reader` usan `client_credentials`. El sujeto identifica la cuenta de servicio. Quienes compartan su secreto tendrán el mismo actor en la auditoría. Keycloak no tiene volumen persistente en esta configuración. Al recrearlo, las claves y los sujetos pueden cambiar. Para usuarios reales usa identidades individuales y un emisor persistente.

Los dos últimos clientes tienen acceso preasignado a la empresa 1. Usa una base de demostración aislada y vacía. Con un volumen reutilizado podrían acceder a datos preexistentes y una empresa nueva podría tener otro ID. No asignes permisos sobre IDs futuros fuera de este ejemplo.

## Riesgos pendientes y operación

- Usa el emisor local solo con datos sintéticos en un entorno aislado. Mantén secretos y tokens fuera de Git, informes y capturas. Protege `.env` con permisos 600 y revisa su origen antes de ejecutar `source .env`, que interpreta su contenido como código de shell. Los usuarios con acceso a Docker pueden leer las variables de los contenedores. Excluye localhost de cualquier proxy y evita imprimir la salida de `scripts/token.sh`. No habilites trazas de cabeceras, cuerpos, parámetros SQL ni `set -x` en los scripts. Revisa también los registros de proxies y del proveedor.
- Los permisos se evalúan con la información del token. Revocar una membresía puede tardar hasta su vencimiento en surtir efecto. Usa tokens breves, por ejemplo de cinco minutos, y sincroniza los relojes. Prueba la rotación de claves con solapamiento y supervisa la disponibilidad del emisor.
- Los filtros de empresa se aplican en la aplicación. El acceso directo a la base, las copias de seguridad y las consultas nuevas requieren controles propios. Restringe las cuentas de base de datos y comprueba el aislamiento de cada nueva ruta con dos empresas.
- Antes de usar datos reales, aplica límites de peticiones y tamaño de cabeceras, restringe los intentos de autenticación en el proveedor y define la retención del historial.
