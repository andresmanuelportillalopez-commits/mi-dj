# Mi DJ

Reproductor Android de música local orientado a listas exactas por género, subgénero y país.
La app **solo lee** tu carpeta de música: nunca borra, mueve ni modifica archivos.

## Compilación automática (GitHub Actions)

Cada cambio ejecuta las pruebas (`:core:test`) y compila un APK `release` firmado siempre con tu misma clave guardada en **GitHub Secrets** (nunca en el repositorio).

### Secrets necesarios
En **Settings → Secrets and variables → Actions → New repository secret**:

| Secret | Valor |
|---|---|
| `KEYSTORE_BASE64` | Contenido completo de `midj.txt` (base64 del `.jks`) |
| `KEYSTORE_PASSWORD` | Contraseña del almacén (*keystore password*) |
| `KEY_ALIAS` | `midj` |
| `KEY_PASSWORD` | Contraseña de la clave (*key password*; si pulsaste Enter, la misma del almacén) |

### Crear la clave desde el celular (Termux)
1. Instala **Termux** desde F-Droid.
2. `pkg update && pkg install openjdk-17`
3. `termux-setup-storage` *(acepta el permiso de almacenamiento cuando aparezca)*.
4. `keytool -genkeypair -v -keystore midj.jks -alias midj -keyalg RSA -keysize 4096 -validity 36500`
5. `base64 -w0 midj.jks > midj.txt && cp midj.jks midj.txt ~/storage/downloads/`
6. Copia el contenido de `midj.txt` en `KEYSTORE_BASE64`, crea los otros 3 Secrets y **guarda `midj.jks` y tus contraseñas** en un lugar seguro.
7. **Borra `midj.txt`** de Descargas y de Termux: `rm midj.txt ~/storage/downloads/midj.txt`.
