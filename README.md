# Cinta

Biblioteca de videos locales y lector de artículos y repositorios públicos para Android 8 o posterior. La reproducción, el historial, las notas y la consulta de contenido guardado funcionan sin conexión. Guardar un enlace, capturar una página dinámica o actualizar una copia requiere internet. No descarga videos.

## Desarrollo

Usa Android Studio con JDK 17, Android SDK 35 y Build Tools 34.0.0. Define ANDROID_HOME o sdk.dir en local.properties. Desde la raíz ejecuta

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
```

La primera compilación resuelve las dependencias desde Google Maven y Maven Central. El APK de prueba se encuentra en `app/build/outputs/apk/debug/app-debug.apk`. Usa `com.cinta.app.debug` para separar sus datos de la instalación definitiva.

## Uso

- Concede acceso a los videos desde Inicio. Android 14 permite seleccionar solo algunos. El filtro inicial de 30 segundos y las carpetas ocultas se modifican en Ajustes.
- Desliza a izquierda o derecha para recorrer el video y en vertical para ajustar brillo o volumen según el lado. Un doble toque salta diez segundos. Mantén pulsado para 2× o mantén pulsado el candado para salir del bloqueo.
- El menú del reproductor permite escuchar con la pantalla apagada, tomar notas, repetir entre A y B y seleccionar subtítulos UTF-8 SRT/VTT. Los formatos de video dependen de los decodificadores del dispositivo.
- Comparte un enlace HTTPS a Cinta o usa **+** en Guardados. Si el texto requiere JavaScript, abre la captura en línea, espera a que aparezca y toca **Guardar página visible**. La copia local contiene texto y recursos compatibles, sin los scripts de la página. Los sitios que exigen iniciar sesión o usan controles de acceso pueden no funcionar.
- GitHub se consulta sin cuenta. Cinta guarda la rama predeterminada y su README. Los enlaces a archivos o ramas del repositorio también llevan al repositorio predeterminado. El ZIP es una instantánea opcional de la revisión guardada. No contiene el historial de Git. Actualizar el README deja el ZIP anterior disponible hasta actualizarlo por separado.
- Los ZIP admiten hasta 512 MiB comprimidos y 50 000 entradas. El visor de archivos de código admite texto UTF-8 de hasta 2 MiB por archivo. El visor no ejecuta el código. Al abrir en Folio se comparte una copia de lectura mediante una URI temporal. Puedes indicar su identificador en Ajustes o elegir la aplicación en el selector del sistema.
- El menú de cada ficha permite cambiar estado, etiquetas y favorito. Para resaltar un fragmento de texto selecciona unas palabras en el lector y pulsa el marcador. Los resaltados sencillos se localizan por coincidencia textual.
- Los videos son archivos originales del dispositivo. La bóveda, los subtítulos importados y la base de datos son privados y se pierden si borras los datos de la app o la desinstalas. Conserva la clave de firma para actualizar sin desinstalar.

## Distribución persistente

El flujo **Compilar Cinta** ejecuta pruebas y Lint y genera el artefacto **Cinta-Debug**. Cada runner puede tener una clave debug diferente. No uses esa variante para una instalación que quieras conservar.

Para distribuir la aplicación con el ID permanente `com.cinta.app`, guarda una única clave de firma en un lugar seguro. Si ya existe una versión instalada, utiliza su mismo almacén y alias. Para una primera instalación puedes generar un almacén privado fuera del repositorio con el JDK.

```sh
keytool -genkeypair -keystore "$HOME/cinta.jks" -storetype JKS -alias cinta -keyalg RSA -keysize 3072 -validity 15000
```

Mantén una copia de seguridad cifrada independiente. En **Settings → Secrets and variables → Actions** del repositorio crea los siguientes secretos. No los pegues en chats, archivos del proyecto ni registros.

| Secreto | Contenido |
|---|---|
| KEYSTORE_BASE64 | Almacén binario convertido a Base64 |
| KEYSTORE_PASSWORD | Contraseña del almacén |
| KEY_ALIAS | Alias de la clave |
| KEY_PASSWORD | Contraseña de la clave |

Con GitHub CLI autenticado y autorizado para administrar secretos puedes cargar el archivo directamente sin imprimir su contenido.

```sh
base64 < "$HOME/cinta.jks" | gh secret set KEYSTORE_BASE64
gh secret set KEYSTORE_PASSWORD
gh secret set KEY_ALIAS
gh secret set KEY_PASSWORD
```

En **Actions → Compilar Cinta → Run workflow**, selecciona main y exige firma. El artefacto **Cinta-APK** incluye el APK de distribución verificado con apksigner y su SHA-256. Cada push a main también lo genera si están configurados los cuatro secretos. Sin secretos un push produce solo el APK de prueba y una advertencia. La ejecución manual que exige firma falla si falta algún secreto.

El código de versión es VERSION_BASE (100000 inicialmente) más el número de ejecución del workflow. El nombre es 1.0.N. Reintentar la misma ejecución conserva su número. Si se recrea o renombra el workflow, establece la variable de repositorio VERSION_BASE a un valor superior al mayor código distribuido antes de publicar. No instales versiones anteriores encima de una nueva.

## Organización

- **data** contiene el catálogo de Room, notas, índice FTS4, sincronización de MediaStore y preferencias DataStore. El catálogo unifica los tres tipos en Item. El esquema inicial exportado vive en app/schemas. Una futura evolución debe añadir una migración sin destruir los datos.
- **domain** contiene las reglas de tiempo, subtítulos, orden y búsqueda.
- **player** conserva el reproductor en MediaSessionService y expone controles mediante MediaController.
- **offline** prepara documentos sanitizados, consulta GitHub y verifica archivos. WorkManager organiza las transferencias y los reintentos.
- **ui** incluye la navegación Compose, las pantallas y la integración de Android con el lector.
- **tools/icon.py** regenera los íconos desde la geometría maestra con CairoSVG. Las fuentes Inter, JetBrains Mono y highlight.js 11.11.1 se distribuyen con sus licencias en assets.

## Verificación en dispositivo

1. Comprobar el inicio sin permisos y luego conceder acceso parcial y completo. Renombrar un video de prueba y cancelar una solicitud de eliminación.
2. Probar rotación, gestos, PiP, bloqueo, controles Bluetooth, audio con pantalla apagada, subtítulos y saltos desde notas.
3. Guardar una guía y un repositorio con ZIP. Activar el modo avión, reiniciar la aplicación y abrir texto, imágenes y código. Probar la entrega a Folio.
4. Retroceder desde un menú hasta el reproductor, carpeta, pestaña e Inicio. Comprobar que Atrás en Inicio minimiza la tarea.
5. Instalar dos versiones release consecutivas con el mismo certificado y confirmar que conservan progreso y favoritos.
