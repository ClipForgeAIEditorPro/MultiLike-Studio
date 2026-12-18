# Streaming Studio — laboratorio 0.1 (nombre provisional)

Primer bloque real de un estudio distribuido Windows → Android. El laboratorio conserva la recepción RTSP de PC por USB y añade una primera salida RTMP desde la cámara + micrófono del teléfono (un destino a la vez, perfil inicial 720p30). Todavía no incluye captura de pantalla Android, editor de escenas ni multistream. No utiliza ZYNK, mapeo de teclado ni inyección en juegos.

## Prueba de extremo a extremo por USB

1. Descomprime el ZIP. En Windows crea `windows/tools/`. Coloca `ffmpeg.exe` (build Windows con ddagrab y h264_qsv), `mediamtx.exe` (versión 1.x que use rtspTransports) y los archivos de platform-tools, incluido adb.exe y sus DLL, en esa carpeta; también se admiten herramientas ya instaladas en PATH. Conserva las licencias de los componentes. Fuentes oficiales: https://ffmpeg.org/download.html , https://github.com/bluenviron/mediamtx/releases , https://developer.android.com/tools/releases/platform-tools . No se incluyen binarios de terceros.
2. Compila el APK mediante el workflow de GitHub incluido, o abre `android` en Android Studio con JDK 17, SDK 35 y Gradle 8.9. En la terminal de Android Studio: `gradle :app:assembleDebug` si Gradle está instalado; también puedes generar el APK desde el IDE. Ruta: `android/app/build/outputs/apk/debug/app-debug.apk`. El proyecto no incluye Gradle Wrapper: Codex puede generarlo con `gradle wrapper --gradle-version 8.9`.
3. Instala el APK de depuración en tu Motorola. Activa depuración USB y autoriza únicamente tu laptop. Conecta un cable de datos. No abras una transmisión pública todavía.
4. En una terminal CMD dentro de `windows`, ejecuta `INICIAR.cmd -Capture test -Software`. Genera barras y un tono de prueba, sin capturar el escritorio. En Android pulsa Conectar. La dirección local ya está configurada. Debes ver la imagen y oír el tono. Pulsa Detener y Ctrl+C en Windows.
5. Ejecuta `INICIAR.cmd` para Desktop Duplication + Intel Quick Sync a 720p30. Abre primero un juego de prueba no sensible. La captura del escritorio incluye toda la pantalla seleccionada; evita mostrar datos privados. Si falla, conserva los registros antes de probar alternativas.
6. Si falla la captura D3D11, prueba `INICIAR.cmd -Capture gdi`. Es una ruta diagnóstica de mayor carga, no el motor definitivo. Si falla QSV, prueba el patrón `INICIAR.cmd -Capture test -Software` para aislar la red; no uses software como configuración de juego habitual.
7. Opcionales: `-Monitor 1` (solo dup), `-Height 1080`, `-Fps 60`. Para enumerar entradas de audio DirectShow: `ffmpeg -list_devices true -f dshow -i dummy`. Usa `-AudioDevice "nombre exacto"` para un micrófono o una entrada Stereo Mix existente.
8. Para audio del sistema instala el artefacto `multilike-audio-windows-x64` del workflow **Core Windows** en `windows/tools/multilike-audio.exe`. Ejecuta `INICIAR.cmd -SystemAudio` para capturar el audio de salida de Windows por WASAPI loopback; también puedes combinarlo con un micrófono mediante `-SystemAudio -AudioDevice "nombre exacto"`. El audio se mezcla a AAC 48 kHz en el mismo flujo RTSP. Requiere un dispositivo de salida de Windows activo. La sincronía A/V y el rendimiento aún requieren pruebas con hardware real.
9. Si Ctrl+C no limpió el servidor, cierra únicamente el proceso mediamtx iniciado por esta prueba, y ejecuta `adb reverse --remove tcp:8554`. No abras puertos ni configures redirección del router.

## Primera salida RTMP desde Android (laboratorio)

1. En la pantalla principal pulsa **Abrir estudio RTMP** y concede Cámara y Micrófono. El laboratorio prepara H.264/AAC mediante MediaCodec/RootEncoder en 1280×720 a 30 fps, si el dispositivo admite ese perfil.
2. Introduce el servidor de ingestión RTMP/RTMPS y la clave de transmisión en sus campos separados. La clave se mantiene solo en memoria mientras la pantalla está abierta; no se guarda en preferencias ni se escribe en los registros de la app.
3. Pulsa **Iniciar emisión**. Usa primero una transmisión privada/no listada o un servidor de pruebas. La conexión activa indica que el servidor RTMP aceptó la sesión; confirma además la recepción en el panel del proveedor.
4. La iteración 0.4 mueve el motor de cámara, micrófono y RTMP a un servicio Android en primer plano, separado de la pantalla del estudio. Al iniciar la emisión aparece una notificación persistente con la acción **Detener**; al volver a la app, el estudio se enlaza de nuevo al servicio. Así se permite continuar la emisión al apagar la pantalla o cambiar temporalmente de aplicación. El comportamiento real en segundo plano, el retorno a la vista previa y la detención desde la notificación siguen pendientes de validación en el Motorola.

**Prueba local sin publicar:** conecta el teléfono por USB con depuración autorizada y ejecuta `windows/INICIAR-SERVIDOR-LOCAL.cmd`. Este arranca MediaMTX sin lanzar captura de escritorio y crea los túneles ADB necesarios. En el estudio Android usa servidor `rtmp://127.0.0.1:1935/live` y clave `test`. El flujo queda en el path `live/test`; puedes abrir `rtsp://127.0.0.1:8554/live/test` en VLC en la PC para comprobar la recepción. Ambos listeners de MediaMTX quedan enlazados solo a `127.0.0.1`, no a la red local ni a Internet. Cierra la ventana del servidor con Ctrl+C para detenerlo y quitar los túneles.

Esta salida es una base de transporte, no el producto final. La captura de pantalla/juegos, audio interno, protección persistente de claves con Android Keystore, escenas, lienzos horizontal/vertical y destinos simultáneos quedan para iteraciones posteriores.

## Diagnóstico

Comparar FPS del juego y CPU/GPU (incluye Video Encode) del Administrador de tareas antes y durante la captura. Registrar resolución, fps y velocidad que informa FFmpeg; Android informa decodificador y fotogramas descartados notificados por Media3. No son mediciones de latencia ni FPS de presentación Android. Para medir retraso, mostrar un cronómetro en Windows y fotografiar ambas pantallas a la vez. Conservar `windows/logs/capture.log`, `server.log`, `server-error.log`. No compartir claves ni ventanas sensibles.

## Arquitectura de producto

- Windows: agente nativo WGC/Direct3D11 + QSV + WASAPI y editor Qt Widgets, con vista previa desactivable. El laboratorio usa FFmpeg/MediaMTX provisionales; su conversión D3D11→CPU→QSV implica copias y todavía no cumple la meta de consumo mínimo.
- Android: Kotlin, MediaCodec con superficies, EGL/OpenGL ES para composición, RootEncoder o clientes RTMP revisados para salidas. Media3 es receptor de diagnóstico, no el futuro motor de composición. Dos lienzos independientes con fuentes compartidas; codificación por formato/perfil compatible; una cola acotada por destino.
- Android guarda el proyecto maestro. Windows envía comandos de edición por canal autenticado y recibe revisiones/confirmaciones, separado del transporte A/V. Recursos locales importados se copian al teléfono; cambios atómicos y persistentes. En caso de perder Windows, conservar la escena y marcar fuente sin señal; cerrar solo el editor no debe parar el capturador.
- TikTok vertical mediante Restream autorizado; horizontal directo a YouTube, Kick, Twitch. No eludir permisos. No publicar sin confirmación. Ningún servidor de nube propio obligatorio.

## Estado verificable

La versión 0.3 quedó compilada y probada por GitHub Actions (`Android lab APK`, ejecución 50379029441). En la rama `studio/core-engine`, la versión 0.4 añade servicio de emisión en primer plano con tipos cámara + micrófono, notificación con acción para detener y control desacoplado de la Activity. El workflow Android de esta iteración debe completar `:app:testDebugUnitTest`, `:app:assembleDebug` y la publicación de `studio-lab-apk` antes de distribuir el APK 0.4. La rama también superó previamente la validación PowerShell y compilación CMake x64 del helper WASAPI (`Core Windows`, ejecución 50379029352). CI verifica compilación y empaquetado, no sustituye la prueba de fondo, RTMP y cámara en un Motorola. Ver `VALIDACION.md`. No interpretar este paquete como una aplicación terminada.
