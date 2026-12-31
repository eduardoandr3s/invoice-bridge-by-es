# Tasks

## 1. Publicación local

- [x] 1.1 Seleccionar y fijar la dependencia compatible y probar el arranque en perfiles local y normal.
- [x] 1.2 Configurar exposición local, seguridad, recursos de UI y desactivación de ejecución interactiva.

## 2. Contrato

- [x] 2.1 Documentar cada ruta activa, DTO, permiso y error con ejemplos sintéticos.
- [x] 2.2 Generar docs/openapi.json y documentar acceso y regeneración en README.

## 3. Verificación

- [x] 3.1 QA debe comparar endpoints reales y documento, validar ejemplos y detectar diferencias en verify.
- [x] 3.2 Seguridad debe comprobar alias, perfiles, ausencia de secretos y protección inalterada de /api.
- [x] 3.3 Ejecutar ./mvnw verify y comprobar la carga de Swagger UI en local.

## Resultado de la verificación

Con Java 21 y springdoc 3.0.3 sobre Spring Boot 4.1.1, `./mvnw verify` superó 41 pruebas de Surefire y 6 de Failsafe. QA contrastó las nueve operaciones con los mapeos MVC y validó los ejemplos y las respuestas reales contra JSON Schema. Seguridad comprobó las rutas de documentación, los alias y los recursos WebJar fuera de local, incluso con un JWT de administración.

Firefox cargó las nueve operaciones en el perfil local sin recursos externos. Se comprobó que la lista de métodos de envío estaba vacía, que no se guardaban credenciales y que el contrato de Tomcat coincidía con `docs/openapi.json`. El README incluye el procedimiento de arranque y regeneración. SECURITY.md documenta el riesgo de exponer la interfaz local mediante un proxy.
