# http-delivery Specification

## Purpose
Conectar InvoiceBridge con proveedores simulados en procesos independientes mediante un contrato HTTP idempotente.

## Requirements

### Requirement: Servicios independientes
El adaptador HTTP SHALL contactar únicamente al simulador configurado para el alias solicitado.

#### Scenario: Independencia
- **WHEN** se detiene FAIL y se envía otra factura a SUCCESS
- **THEN** SUCCESS sigue disponible y la caída de FAIL queda limitada a sus propias solicitudes

#### Scenario: Destino no permitido
- **WHEN** se aporta una URL como proveedor o se recibe una redirección
- **THEN** la URL de entrada se rechaza con 400 o la redirección queda sin seguir y no se reenvían credenciales

#### Scenario: Configuración incompleta
- **WHEN** se inicia el modo HTTP sin destino o credencial para un alias, o con un destino sin TLS no autorizado de forma explícita
- **THEN** la aplicación no arranca y el error no incluye credenciales

#### Scenario: Datos enviados
- **WHEN** se entrega una factura
- **THEN** el proveedor solo recibe la clave, un identificador opaco, el número, amount y currency, junto con su propia credencial y sin el JWT ni datos del cliente

### Requirement: Resultado de un intento
El gateway SHALL distinguir aceptación, error transitorio, rechazo definitivo y resultado incierto.

#### Scenario: Recuperación
- **WHEN** RECOVER devuelve 503 y luego un recibo válido
- **THEN** el envío termina SENT con dos intentos registrados

#### Scenario: Límite
- **WHEN** el proveedor persiste en 429, 503 o timeout
- **THEN** se registran tres intentos como máximo y no se declara éxito

#### Scenario: Rechazo
- **WHEN** el proveedor responde 401 o 422
- **THEN** se registra un único intento fallido y no se guarda el cuerpo remoto

#### Scenario: Respuesta inválida
- **WHEN** un 200 omite el recibo o supera el límite de tamaño
- **THEN** la factura no pasa a SENT y se conserva la clave para reconciliación

### Requirement: Idempotencia
Cada entrega lógica SHALL conservar su clave y una sola aceptación remota.

#### Scenario: Respuesta perdida
- **WHEN** el simulador guarda la entrega y se pierde la respuesta antes de confirmar
- **THEN** repetir el envío con la misma clave devuelve el recibo original sin crear otra entrega

#### Scenario: Conflicto
- **WHEN** se reutiliza una clave con contenido diferente
- **THEN** el simulador devuelve 409 y conserva el recibo previo y la entrega queda pendiente de conciliar

### Requirement: Reserva y conciliación
El sistema SHALL reservar cada entrega antes de la llamada y conservar los resultados inciertos hasta obtener un recibo.

#### Scenario: Envío en curso
- **WHEN** llega otra solicitud mientras la factura tiene un envío sin terminar
- **THEN** recibe 409 sin llamar al proveedor ni registrar intentos

#### Scenario: Reserva caducada
- **WHEN** el proceso cae tras la aceptación remota y la reserva vence
- **THEN** un trabajador recupera sin intervención el recibo original con la misma clave y la factura pasa a SENT

#### Scenario: Cambio de proveedor
- **WHEN** se agotan los intentos con algún timeout y se solicita otro proveedor
- **THEN** recibe 409 y la entrega conserva su clave hasta conciliar con el proveedor original

#### Scenario: Conciliación
- **WHEN** se repite el envío de una entrega incierta al mismo proveedor
- **THEN** se acepta con 202 y recupera el recibo original con la misma clave

#### Scenario: Confirmación tardía
- **WHEN** un trabajador intenta registrar su resultado después de que otro recuperó la reserva
- **THEN** se descarta y no altera el estado, el recuento ni la auditoría

#### Scenario: Fallo de auditoría
- **WHEN** no se puede registrar el resultado de un intento
- **THEN** ese intento no modifica la factura, se conservan los anteriores y la clave permite recuperar la entrega

#### Scenario: Cambio de modo
- **WHEN** se solicita en modo local una entrega pendiente de conciliar en modo HTTP
- **THEN** recibe 409 y la factura no pasa a SENT
