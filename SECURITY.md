# Seguridad de InvoiceBridge

La API usa HTTP Basic sin sesiones. Cada petición necesita credenciales. Usa HTTPS fuera de localhost y evita registrar la cabecera `Authorization`.

| Cuenta | Acceso |
| --- | --- |
| `reader` | Consulta mediante GET y HEAD de todas las empresas |
| `admin` | Consulta y escritura en todas las empresas |

Las propiedades obligatorias `bridge.admin-password` y `bridge.reader-password` configuran las dos cuentas en memoria al arrancar. Proporciona secretos aleatorios distintos de hasta 72 bytes para BCrypt y mantenlos fuera del repositorio. Reinicia el servicio para rotarlos. El almacén de usuarios conserva hashes BCrypt.

La API responde con 401 ante credenciales ausentes o incorrectas y con 403 si faltan permisos. Las escrituras autorizadas exigen `Content-Type: application/json`, incluso sin cuerpo. Otro formato devuelve 415.

Los navegadores pueden reenviar credenciales Basic automáticamente. Para evitar peticiones de escritura desde formularios externos, la API exige JSON y mantiene cerrado CORS. GET y HEAD deben seguir libres de efectos de escritura. Antes de admitir otros formatos, abrir CORS o añadir una interfaz web, revisa la protección CSRF.

Estas cuentas sirven para una demostración compartida. Antes de usar datos reales, incorpora identidades individuales, permisos por empresa y límites de intentos de autenticación.
