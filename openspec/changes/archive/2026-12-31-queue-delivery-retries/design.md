# Design

## Context

La entrega HTTP ya guarda en `delivery` una clave estable, una reserva con versión y los resultados inciertos. Cada intento se confirma por separado. El cambio conserva ese contrato y traslada la ejecución de la petición a un trabajador recuperable.

## Goals / Non-Goals

**Objetivo.** Responder al confirmar la persistencia, tolerar reinicios y limitar el trabajo concurrente.

**Fuera de alcance.** Broker externo, cancelación, ejecución exactamente una vez en la red, reparto por empresa y consola administrativa.

## Decisions

### Contrato y estados

El POST autorizado confirma en la misma transacción la factura QUEUED, el trabajo y su auditoría `QUEUE_<proveedor>`. Devuelve 202 con el resumen de la factura y Location al detalle, como ruta relativa para no depender de la cabecera Host.

| Estado | Significado | Admite otro envío |
| --- | --- | --- |
| PENDING | Sin envíos completados | Sí |
| QUEUED | Solicitud confirmada, sin intentos en esta solicitud | No |
| PROCESSING | Intento en curso o a la espera de recuperar una reserva | No |
| RETRY_WAIT | Intento fallido con otro programado | No |
| SENT | Entregada | No |
| FAILED | Solicitud terminada sin confirmar la entrega | Sí |

Las solicitudes no admitidas devuelven 409. Un resultado incierto termina en FAILED y solo admite el mismo proveedor y modo.

### Cola PostgreSQL

Ampliar `delivery` en lugar de crear una tabla de trabajos. Una entrega solo puede tener una solicitud activa, de modo que la fila ya identifica el trabajo y su clave, y la unicidad de `active_invoice_id` impide dos trabajos por factura. La migración V5 añade empresa, sujeto, ordinal del intento y `next_run_at`. Un trabajo está programado si `next_run_at` tiene valor. No se guarda el JWT ni ningún dato derivado salvo el sujeto.

La clave foránea compuesta `(company_id, invoice_id)` hace imposible un trabajo de otra empresa. Una restricción exige empresa, sujeto y ordinal a todo trabajo programado.

El trabajador reclama las entregas vencidas de una en una con `FOR UPDATE SKIP LOCKED` y confirma la reserva antes de llamar al proveedor. Reclamar solo lo que se va a ejecutar evita que una reserva venza esperando turno. Solo el dueño de la versión vigente puede registrar el resultado.

Orden de bloqueo. El trabajador bloquea la entrega y luego la factura. La solicitud bloquea la factura y solo escribe la entrega si no está programada, situación en la que ningún trabajador la reclama. Así no puede haber un interbloqueo.

### Trabajadores por proveedor

Cada proveedor tiene sus propios hilos, dos de forma predeterminada. Un proveedor que agota los plazos solo retrasa su cola y se mantiene la independencia exigida por `http-delivery`. Cada hilo consulta la cola cada segundo y la vacía antes de volver a esperar. `bridge.delivery.workers=0` detiene el consumo y sigue aceptando solicitudes.

Al parar la aplicación, los hilos terminan el intento en curso y dejan el resto en la cola.

### Reintentos

El primer intento se ejecuta en cuanto hay un hilo libre. Ante un fallo recuperable, esperar 5 s y luego 30 s desde el registro del intento, configurables, con reloj inyectable. El tercer fallo termina la solicitud. Una respuesta definitiva detiene los reintentos. Cada solicitud reinicia el ordinal y conserva el recuento acumulado de la factura. Un error inesperado del adaptador cuenta como intento incierto, para que un trabajo defectuoso no se repita sin límite.

Cada registro guarda el actor original, la empresa y el resultado junto con el cambio de estado. `OperationLog` recibe el actor de forma explícita porque en segundo plano no hay usuario autenticado.

### Recuperación

Una reserva vencida se reclama con versión nueva y el mismo ordinal y clave. El intento se registra una sola vez aunque se repita la llamada física. Como la llamada anterior pudo llegar al proveedor, la entrega pasa a ser incierta hasta obtener un recibo. Una confirmación tardía se descarta y se anota en el registro de la aplicación.

### Cambio de modo

El trabajador solo reclama entregas de su propio modo, local o HTTP. Los trabajos del otro modo esperan en la cola a que se restaure.

## Migration Plan

1. Detener la versión anterior. Una entrega síncrona interrumpida queda activa y sin programar, con su clave.
2. Arrancar la versión nueva, que aplica V5. Las entregas interrumpidas no se encolan solas porque no consta quién las autorizó. Al repetir el envío al mismo proveedor se concilian con su clave original, tras vencer la reserva.
3. Para volver atrás, cerrar la entrada de envíos, esperar a que no queden trabajos programados y arrancar la versión anterior. Las columnas de V5 admiten sus escrituras.

## Risks / Trade-offs

Un trabajador lento puede perder su reserva. La aplicación no arranca si la reserva no supera el plazo de un intento y se prueban las respuestas tardías.

Recuperar una reserva no cuenta como intento. Si el proceso cae en cada llamada o el resultado nunca se puede guardar, la llamada se repite al vencer cada reserva con la misma clave. Contarla podría agotar la solicitud sin haber contactado con el proveedor.

Los plazos usan el reloj de cada instancia. Un desfase mayor que el margen de la reserva puede repetir una llamada, con la misma clave. Los relojes deben estar sincronizados.

Una empresa con muchos envíos puede retrasar a otras que usen el mismo proveedor. La cola acota los hilos ocupados, no el reparto.
