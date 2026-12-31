# delivery-queue Specification

## Purpose
Programar envíos duraderos y reintentos asíncronos con recuperación ante reinicios y consulta del estado.

## Requirements

### Requirement: Aceptación duradera
El endpoint SHALL responder 202 solo tras confirmar un trabajo autorizado y su auditoría.

#### Scenario: Alta
- **WHEN** un administrador envía una factura pendiente con el trabajador detenido
- **THEN** recibe 202, estado QUEUED y Location al detalle sin realizar llamadas al proveedor

#### Scenario: Doble solicitud
- **WHEN** dos envíos concurrentes compiten por una factura pendiente
- **THEN** uno obtiene 202 y otro 409 y queda un único trabajo activo

#### Scenario: Trabajo activo
- **WHEN** se solicita un envío para una factura en QUEUED, PROCESSING o RETRY_WAIT
- **THEN** recibe 409 sin alterar el trabajo, su plazo ni la auditoría

#### Scenario: Fallo local
- **WHEN** no se puede guardar la auditoría de encolado
- **THEN** no se devuelve 202 ni queda un trabajo parcial

### Requirement: Procesamiento diferido
El trabajador SHALL respetar los plazos, el aislamiento de empresa y el límite de tres intentos lógicos por solicitud.

#### Scenario: Espera progresiva
- **WHEN** el primer y segundo intento fallan temporalmente
- **THEN** se muestra RETRY_WAIT y los intentos siguientes no empiezan antes de 5 y 30 segundos respectivamente con la configuración predeterminada

#### Scenario: Rechazo permanente
- **WHEN** el proveedor devuelve 422
- **THEN** el trabajo pasa a FAILED tras un intento sin programar otro

#### Scenario: Identidad
- **WHEN** el token del solicitante expira después del encolado
- **THEN** el trabajo autorizado mantiene el sujeto y empresa originales sin almacenar el token y otro ámbito no puede consultar la factura

#### Scenario: Trabajo inconsistente
- **WHEN** se intenta guardar un trabajo sin sujeto, sin empresa o con una empresa distinta de la de la factura
- **THEN** la base de datos lo rechaza

#### Scenario: Error inesperado
- **WHEN** el adaptador lanza una excepción durante un intento
- **THEN** se registra como intento incierto, cuenta para el límite y los demás trabajos continúan

### Requirement: Independencia entre proveedores
La cola SHALL procesar cada proveedor con capacidad propia y solo en el modo de entrega en que se aceptó el trabajo.

#### Scenario: Proveedor lento
- **WHEN** todos los trabajadores de un proveedor esperan respuesta y se acepta un envío para otro
- **THEN** el segundo se entrega sin esperar a los primeros

#### Scenario: Modo distinto
- **WHEN** arranca en modo local una instancia con trabajos aceptados en modo HTTP
- **THEN** esos trabajos siguen en la cola sin intentos y la factura no pasa a SENT

### Requirement: Recuperación de reservas
El sistema SHALL recuperar trabajos vencidos sin duplicar la aceptación ni el recuento lógico.

#### Scenario: Caída tras entrega
- **WHEN** el trabajador cae tras la aceptación remota y vence su reserva
- **THEN** otro trabajador recupera el recibo con la misma clave y confirma SENT una sola vez

#### Scenario: Confirmación tardía
- **WHEN** el primer trabajador vuelve con una versión de reserva caducada
- **THEN** su actualización no sobrescribe el resultado confirmado

#### Scenario: Varios trabajadores
- **WHEN** dos trabajadores consultan a la vez una cola con dos trabajos vencidos
- **THEN** cada uno reclama un trabajo distinto sin esperar al otro

#### Scenario: Parada ordenada
- **WHEN** se detiene la aplicación con un intento en curso y otros trabajos en cola
- **THEN** el intento se registra y los demás trabajos quedan programados para el siguiente arranque

#### Scenario: Envío síncrono interrumpido
- **WHEN** se actualiza con una entrega activa de la versión síncrona y se repite el envío al mismo proveedor tras vencer su reserva
- **THEN** se acepta con la clave original y la entrega se trata como incierta hasta obtener un recibo

### Requirement: Reparto entre empresas
La cola SHALL alternar los intentos de cada proveedor entre las empresas con trabajos vencidos, empezando por la que lleva más tiempo sin turno en ese proveedor.

#### Scenario: Empresa con muchos envíos
- **WHEN** una empresa tiene 60 trabajos vencidos y otra acepta después uno para el mismo proveedor
- **THEN** el siguiente hilo que queda libre intenta el de la segunda empresa

#### Scenario: Turno rotatorio
- **WHEN** tres empresas tienen varios trabajos vencidos del mismo proveedor y los atiende un solo hilo
- **THEN** cada una recibe un intento antes de que ninguna reciba el segundo

#### Scenario: Orden dentro de la empresa
- **WHEN** a una empresa con varios trabajos vencidos le llega el turno
- **THEN** se intenta el que venció antes

#### Scenario: Reintentos y recuperaciones
- **WHEN** una empresa tiene un reintento o una reserva vencidos y otra lleva más tiempo sin turno
- **THEN** se atiende primero a la otra y el reintento o la recuperación consumen el turno de su empresa

#### Scenario: Regreso tras inactividad
- **WHEN** una empresa que llevaba tiempo sin envíos acepta varios a la vez
- **THEN** recibe un turno y pasa al final, sin compensación por el tiempo inactivo

#### Scenario: Una sola empresa
- **WHEN** solo una empresa tiene trabajos vencidos de un proveedor
- **THEN** puede ocupar todos los hilos de ese proveedor a la vez

#### Scenario: Hilos simultáneos
- **WHEN** varios hilos reclaman trabajos a la vez
- **THEN** cada uno obtiene un trabajo distinto sin esperar a los demás y solo coinciden en una empresa si ninguna otra con trabajos libres tiene el turno disponible

#### Scenario: Turnos por proveedor
- **WHEN** una empresa acaba de recibir un turno en un proveedor y tiene un trabajo vencido en otro
- **THEN** su posición en el segundo no cambia

#### Scenario: Cola anterior a la actualización
- **WHEN** arranca la versión con reparto y hay trabajos aceptados por la versión anterior
- **THEN** esos trabajos participan en el reparto sin repetir la solicitud

#### Scenario: Solicitud sin confirmar
- **WHEN** la solicitud de envío se revierte
- **THEN** no queda un turno para esa empresa si no lo tenía
