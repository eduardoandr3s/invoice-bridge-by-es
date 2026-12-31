# Design

## Context

Actualmente hay nueve operaciones de negocio bajo /api. La autenticación, los esquemas y los códigos de envío evolucionarán con los demás cambios.

## Goals / Non-Goals

**Objetivo.** Disponer de un contrato reproducible de la versión que se ejecuta.

**Fuera de alcance.** Publicar documentación en Internet, generar SDK y habilitar cambios de datos desde la interfaz compartida.

## Decisions

### Generación

Evaluar una versión de springdoc-openapi compatible con el Spring Boot del POM mediante prueba de arranque. Usar anotaciones en las fronteras HTTP y configuración global en web. Incluir operationId estable, etiquetas por recurso, restricciones, cabeceras, estados y formatos de error reales. No publicar tipos JPA ni contratos internos.

### Disponibilidad

Habilitar /v3/api-docs y /swagger-ui/index.html solo en el perfil local ligado a localhost. Limitar excepciones del filtro a los recursos de documentación. Desactivar envío de operaciones desde la UI y persistencia de credenciales. Deshabilitar también alias, configuración y recursos de Swagger fuera de local.

### Evolución

Generar docs/openapi.json normalizado, sin host dinámico. Comparar métodos y rutas con RequestMappingHandlerMapping y validar ejemplos con MockMvc. El perfil inicial describe Basic y envío 200 si siguen activos. Al aplicar JWT, líneas o cola, actualizar en el mismo cambio los esquemas, ejemplos y la referencia para Bearer, desglose o 202 respectivamente.

## Risks / Trade-offs

Un fichero estático puede quedar desactualizado. Hacer fallar verify ante divergencias sin revisar y documentar cómo regenerar el fichero de referencia. Los ejemplos usarán datos sintéticos.

### Versión actual

Evaluar springdoc 3.0.3 con Boot 4.1.1 y generar OpenAPI 3.1 para las nueve operaciones con Bearer y envío síncrono. El contrato de alta distingue amount y lines. El detalle conserva los dos formatos históricos y desglosados. Normalizar el servidor como ruta relativa y comparar la referencia incluso en la compilación Docker. Comprobar ejemplos con MockMvc y JSON Schema.

El perfil local escucha en 127.0.0.1. Habilitar únicamente las lecturas del JSON, la configuración y los recursos de Swagger UI. Bloquear la exposición genérica de recursos estáticos, incluidos WebJars, en ambos perfiles.
