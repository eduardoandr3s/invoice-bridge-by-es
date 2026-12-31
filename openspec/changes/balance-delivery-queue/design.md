# Design

## Context

Cada proveedor tiene sus propios hilos, dos por instancia de forma predeterminada. Cada hilo reclama el trabajo vencido más antiguo con `FOR UPDATE SKIP LOCKED` y ocupa su tiempo hasta 4 s si el proveedor no responde. El recurso escaso es ese tiempo de hilo, y hoy lo consume la empresa que llegó antes.

## Goals / Non-Goals

**Objetivo.** Que el retraso de una empresa dependa de cuántas empresas esperan, no de cuántos envíos acumulan las demás.

**Fuera de alcance.** Prioridades o pesos por empresa, límite de trabajos pendientes, reparto entre usuarios de una misma empresa y capacidad reservada.

## Decisions

### Un turno por intento

Un turno equivale a un intento reclamado, sea el primero, un reintento o la recuperación de una reserva vencida, porque todos ocupan un hilo. Todas las empresas pesan lo mismo. Va primero la que lleva más tiempo sin turno en ese proveedor, y la que nunca ha tenido uno pasa delante. Tras recibirlo queda la última. Una empresa inactiva no acumula turnos, solo conserva su posición.

Dentro de la empresa se mantiene el orden actual, por `next_run_at` e `id`.

### Turno guardado

La tabla `delivery_turn` guarda el último turno por proveedor y empresa. Cada turno nuevo es el mayor del proveedor más uno, sin depender de los relojes de las instancias ni de una secuencia que pueda quedar atrasada al restaurar una copia. Dos empresas atendidas a la vez pueden empatar y entonces decide su ID.

La solicitud de envío crea la fila de su empresa si no existe, en la misma transacción que el trabajo. Lo comprueba antes de insertar, porque una inserción con conflicto esperaría a quien estuviera moviendo esa fila. Cada instancia crea al arrancar, y después cada minuto, las que falten para los trabajos ya programados. Así participan en el reparto los aceptados por una versión anterior, incluso después de volver a ella y actualizar otra vez.

### Reclamación en dos pasos

1. Listar hasta 50 empresas con algún trabajo vencido del proveedor y modo, por orden de turno, sin bloquear nada.
2. Recorrerlas bloqueando el turno con `SKIP LOCKED`. En la primera que lo tenga libre y sin cambios desde la lista, bloquear su trabajo más antiguo, también con `SKIP LOCKED`, reservarlo y avanzar el turno.

Si otros hilos tienen todos los turnos, una segunda vuelta toma el primer trabajo libre sin exigir el turno. Así una sola empresa puede ocupar todos los hilos y un trabajador nunca espera a otro, como exige la especificación vigente. Quien toma un trabajo de ese modo no puede mover un turno ajeno. Lo mueve quien lo tiene bloqueado, también si ya no encuentra trabajo. Sin el bloqueo del turno, los demás hilos seguirían viendo primera a una empresa hasta que se confirmase su reclamación, y la atenderían varias veces seguidas.

El trabajador solo espera por la factura de una entrega programada. La solicitud bloquea la factura, escribe una entrega sin programar y crea el turno si falta. Solo puede esperar a otra solicitud que esté creando ese mismo turno. El trabajador nunca espera por la factura de esa solicitud, porque su entrega aún no es visible. No hay interbloqueo.

El índice `(provider, gateway, company_id, next_run_at)` sustituye al actual, que deja de usarse.

### Alternativas descartadas

Se compararon con un prototipo en SQL sobre PostgreSQL 17, con 20.000 trabajos vencidos de 200 empresas, la mitad de una sola y anteriores al resto, 200.000 entregas terminadas y 5.200 empresas.

| Alternativa | Resultado en 200 turnos | Motivo |
| --- | --- | --- |
| Orden de llegada, actual | Una empresa atendida | No reparte |
| Primero la empresa con menos intentos en curso | Con dos hilos, la mitad de los turnos para una. Con uno, todos | Depende de los hilos y no recuerda turnos |
| Límite de trabajos por empresa | No medido | Acota la espera sin repartirla y obliga a rechazar solicitudes |
| Una sola consulta ordenada por turno y plazo | Reparte | Ordena todos los trabajos de la empresa elegida, 23 ms con 10.000 |
| Turno guardado en dos pasos | 200 empresas atendidas | Elegida |

### Coste

Medido con la implementación final y los mismos datos. Cada valor es la mediana de 300 reclamaciones completas, con sus bloqueos y escrituras.

| Situación | Orden de llegada | Turnos |
| --- | --- | --- |
| 200 empresas con envíos | 6,2 ms, 1 empresa atendida | 9,4 ms, 200 empresas atendidas |
| 5.000 empresas inactivas delante | No le afecta | 25 ms |
| Cola vacía | 1,3 ms | 2,3 ms |
| Reclamaciones en 6 s con ocho hilos sin pausa | 4.615 | 2.765 |

La última fila es el peor caso, porque los hilos no hacen nada más. En uso normal cada reclamación va seguida de una llamada al proveedor. No hubo errores ni trabajos reclamados dos veces. Son medidas de un equipo de desarrollo con datos sintéticos y sirven para comparar, no como previsión de rendimiento.

## Migration Plan

1. Detener la versión anterior, como en V5. Sus solicitudes no crean el turno y sus trabajadores no lo respetan.
2. Arrancar la versión nueva, que aplica V6 y crea los turnos de los trabajos programados. No hace falta vaciar la cola.
3. Para volver atrás basta con arrancar la versión anterior. Ignora la tabla de turnos y recupera el orden de llegada, con una consulta más lenta si hay muchos trabajos porque V6 retira su índice.

## Risks / Trade-offs

Dos hilos pueden coincidir en una empresa aunque otra tenga trabajos libres, si un tercero mueve el turno de esa otra entre la lista y el bloqueo. Dura milisegundos y el orden sigue alternando. Evitarlo exigiría que los hilos se esperasen.

Si una instancia se detiene con una reclamación sin confirmar, el turno de esa empresa queda retenido y solo se atiende cuando ninguna otra tiene trabajos libres. Termina al cerrarse la conexión con la base. `idle_in_transaction_session_timeout` de PostgreSQL acota esa espera. Las solicitudes de la empresa se siguen aceptando.

Un envío espera a que quede libre un hilo aunque su empresa vaya primera. El reparto no interrumpe intentos en curso.

El coste crece unos 3 µs por cada empresa inactiva que va delante. Se vuelve apreciable a partir de miles de empresas por proveedor. Retirar los turnos antiguos lo resolvería y queda para cuando haga falta.

La espera crece con el número de empresas activas. Quien administre varias empresas obtiene un turno por cada una. Solo la administración de la plataforma puede crearlas.

La cola sigue sin límite de trabajos por empresa. El exceso retrasa sobre todo a quien lo genera, aunque ocupa espacio en la base.
