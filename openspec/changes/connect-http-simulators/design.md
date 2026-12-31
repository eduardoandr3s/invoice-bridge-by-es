# Design

## Context

El contrato actual recibe proveedor e intento y devuelve un booleano. DeliveryService mantiene un bloqueo mientras simula hasta tres intentos. El proveedor HTTP necesita un identificador de entrega que sobreviva a una respuesta perdida.

## Goals / Non-Goals

**Objetivo.** Probar una frontera de red real sin conectar servicios comerciales.

**Fuera de alcance.** Cola en segundo plano, credenciales reales, documentos fiscales completos y nuevas rutas públicas para seleccionar destinos.

## Decisions

### Simuladores independientes

Construir una imagen separada con tres servicios Compose y almacenamiento independiente. SUCCESS acepta, FAIL responde 503 y RECOVER falla la primera vez por entrega y después acepta. Exponer POST /deliveries solo en redes internas, una por proveedor, compartidas con la API. Configurar cada destino y credencial por alias en el servidor. No aceptar URL del cliente, redirecciones ni credenciales del usuario. Usar TLS fuera de la red local aislada. El arranque en modo HTTP falla si falta un destino o una credencial, o si un destino usa HTTP sin la opción explícita `allow-plaintext`, que solo activa Compose.

El simulador usa la biblioteca estándar de Python y SQLite. Queda fuera del JAR y demuestra que el contrato no depende de clases compartidas.

### Contrato de un intento

Enviar Idempotency-Key y un DTO inmutable con identificador opaco de factura, número, amount y currency EUR. Aceptar solo 200 o 201 con receiptId válido. Guardar la aceptación por clave y huella del contenido antes de responder, devolver el mismo recibo al repetir y 409 si cambia el contenido. No guardar rechazos transitorios como aceptación. Timeout de conexión 1 s, respuesta 3 s y máximo 64 KiB, configurables. El plazo cubre también la lectura del cuerpo, porque el timeout de petición de java.net.http termina al recibir las cabeceras.

El identificador opaco es un UUID aleatorio guardado con la entrega. No se deriva del ID interno ni permite relacionar la factura entre proveedores.

### Estado y concurrencia

Crear delivery en invoices con FK a factura, proveedor, clave única, estado, vencimiento de reserva y recibo. Reservar con bloqueo breve y unicidad de entrega activa por factura, confirmar después en otra transacción junto con OperationLog. Reutilizar la clave para la misma factura y proveedor ante reintentos y recuperaciones. Si el resultado es incierto, impedir cambiar de proveedor hasta reconciliar. Una reserva caducada admite recuperación con la misma clave.

La reserva dura 30 s, configurables, y se renueva al registrar cada intento. Debe superar el plazo de un intento o la aplicación no arranca. Cada reserva incrementa una versión y solo su dueño puede registrar resultados, de modo que una respuesta tardía no sobrescribe otra confirmación.

Cada intento se confirma en su propia transacción con su auditoría y el recuento de la factura. Una caída entre intentos conserva los ya registrados. La factura mantiene su estado anterior hasta el resultado final. Si falla la confirmación, la reserva sigue el mismo camino que una caída del proceso.

### Clasificación

Mantener el POST síncrono y la respuesta 200 con SENT o FAILED hasta la propuesta asíncrona. El adaptador realiza una sola llamada. Invoices controla hasta tres intentos para timeout, fallo de conexión, 408, 429 y 5xx. Tratar otros 4xx y redirecciones como definitivos. Una aceptación ilegible requiere reconciliación con la misma clave. Evitar reintentos automáticos del cliente HTTP.

| Respuesta | Reintento | Pudo aceptarse |
| --- | --- | --- |
| 200 o 201 con recibo válido | No | Aceptada |
| Conexión fallida, 408, 429, 503 | Sí | No |
| Timeout, conexión cortada, otros 5xx | Sí | Sí |
| 2xx sin recibo válido o excesivo, 409 | No | Sí |
| 3xx y otros 4xx | No | No |

Un 409 indica que el proveedor ya guarda un recibo para la clave con otro contenido, por lo que tampoco permite cambiar de proveedor.

Si algún intento pudo aceptarse, la entrega queda incierta hasta obtener un recibo, aunque los intentos posteriores fallen con claridad. La solicitud responde FAILED y la auditoría registra `SEND_<proveedor>_UNCERTAIN`. Enviar de nuevo al mismo proveedor concilia con la clave original. Pedir otro proveedor devuelve 409. Una reserva caducada se considera incierta.

### Cambio de modo

Cada entrega guarda el modo, local o HTTP, con el que se reservó. Una entrega sin conciliar solo puede continuar en ese modo. Así el proveedor en memoria no puede declarar entregada una factura pendiente en un proveedor HTTP.

## Risks / Trade-offs

Una transacción local no revierte una aceptación remota. Simular pérdida de respuesta y caída antes de confirmar. Conservar reservas pendientes al cambiar la configuración y conciliar contra el mismo proveedor antes de volver al modo local.

Una entrega incierta contra un proveedor que nunca acepta queda bloqueada. Se resuelve de forma manual tras comprobar con el proveedor que no existe recibo. La guía incluye la consulta y la corrección.

Una petición retiene su hilo hasta 12 s con los plazos predeterminados, sin ocupar una conexión a la base. queue-delivery-retries elimina esa espera.
