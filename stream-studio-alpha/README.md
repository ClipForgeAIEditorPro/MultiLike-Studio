# MultiLike Studio — laboratorio 0.11

El flujo principal del producto es **Laptop → Celular → Plataforma**: Windows aporta por separado el juego/ventana, la webcam, el micrófono y el audio del sistema; Android actúa como director, compone la escena y genera la emisión final. La cámara del teléfono queda como modo opcional, no como requisito. El laboratorio 0.11 ya enumera fuentes Windows, permite iniciar/detener capturas individuales desde Android y previsualiza hasta dos señales de vídeo RTSP en un lienzo: juego/ventana de fondo y webcam flotante. Puedes arrastrar capas, cambiar tamaño con dos dedos y guardar su posición. Esta vista todavía no es la señal final RTMP: mezcla de audio, compositor conectado al encoder y salida pública de esa escena siguen en construcción. El modo RTMP desde cámara/pantalla del teléfono es autónomo y secundario. El emisor Android 0.8 selecciona automáticamente el primer perfil que prepara (720p30 → 540p30 → 480p30 → 360p30), con reconexión RTMP acotada a cinco intentos. En Android 10+ el modo de pantalla intenta mezclar micrófono y audio interno de aplicaciones que permitan AudioPlaybackCapture. No utiliza ZYNK, mapeo de teclado ni inyección en juegos.

## Flujo de producto objetivo

- **Laptop:** descubre y captura cada fuente por separado, y la ofrece al teléfono por una conexión local autenticada.
- **Celular:** permite seleccionar juego/ventana, cámara, micrófono y audio del sistema; ordena y transforma las capas; mezcla los volúmenes; compone la escena y codifica la salida final.
- **Transmisión:** el teléfono envía la escena terminada al destino RTMP. La laptop no debe obligar a usar una escena ya mezclada ni convertirse en la salida principal.
- **Sin nube obligatoria:** emparejamiento local por USB o red privada; nunca abrir puertos del router por defecto.

La especificación técnica y el orden de construcción están en ARQUITECTURA-PC-MOVIL.md.

## Catálogo local de fuentes Windows

El catálogo windows/FUENTES.ps1 devuelve ventanas activas, cámaras y micrófonos DirectShow y, si está instalado el helper, el audio de salida WASAPI. El agente windows/AGENTE-LOCAL.ps1 queda ligado a 127.0.0.1 y expone el catálogo, estado e inicio/parada por fuente; Android lo alcanza únicamente por el túnel USB ADB. Cada captura se publica a rtsp://127.0.0.1:8554/src-... con su propio identificador. El parser y el agente tienen pruebas automáticas en el workflow Core Windows.


## Control de fuentes desde el celular (0.10.0-lab)

1. Coloca `ffmpeg.exe` y `mediamtx.exe` en `windows/tools/` o asegúrate de que estén en PATH. El FFmpeg debe incluir DirectShow, GDI grab y `h264_qsv`. Para audio del sistema copia el artefacto `multilike-audio.exe` del workflow Core Windows en la misma carpeta. ADB/platform-tools también debe estar disponible.
2. Instala el APK 0.10.0-lab, conecta el Motorola por USB, activa Depuración USB y autoriza la laptop.
3. Ejecuta `windows/INICIAR-SERVIDOR-LOCAL.cmd`. Se inicia MediaMTX y el agente local; se crean túneles ADB para RTSP/RTMP y el control de fuentes. No se abre ningún puerto del router ni de la red Wi-Fi.
4. En el teléfono entra en **Fuentes de mi laptop**, pulsa **Actualizar fuentes y estados** y activa por separado el juego/ventana, la webcam, el micrófono o el audio del sistema.
5. Cada fuente tiene un flujo independiente: ventana/juego y webcam se codifican con Intel Quick Sync H.264; micrófono y WASAPI se convierten a AAC. La captura de ventana usa GDI como ruta provisional y puede no servir para juegos en pantalla completa exclusiva; prueba primero ventana o pantalla sin bordes.
6. El teléfono muestra el estado y la dirección RTSP de cada flujo. **Esta iteración todavía no reproduce esas señales en un lienzo multicapa ni las transmite como una escena final**: esa es la siguiente parte del motor Android. Detén las fuentes individualmente al terminar. Ctrl+C en Windows cierra el agente, MediaMTX y los túneles USB.


## Editor de escena en Android (0.11.0-lab)

1. Arranca el agente/MediaMTX desde Windows con \`windows/INICIAR-SERVIDOR-LOCAL.cmd\` y activa en **Fuentes de mi laptop** la ventana/juego y la webcam.
2. Pulsa **Abrir escena**. El teléfono pide los streams RTSP individuales por USB y muestra como máximo dos capas de vídeo al mismo tiempo para limitar la carga de decodificación.
3. La ventana/juego se coloca como fondo y la cámara como PiP. Arrastra cada capa para cambiar su posición; usa dos dedos para cambiar su tamaño; toca una capa para traerla al frente. La posición, tamaño y orden se guardan localmente en el teléfono.
4. El panel inferior muestra micrófono y audio del sistema cuando están activos. En esta versión se detectan y publican por separado, pero todavía no se mezclan ni se envían a la salida final.
5. La conexión de vista previa usa RTSP sobre TCP, apta para el túnel USB ADB. El estado de cada reproductor indica si Media3 recibió la señal o si falló la conexión.
6. No inicies todavía un directo público esperando que el lienzo sea el programa RTMP: esta etapa es previsualización/composición local. La integración del compositor con el codificador final y el mezclador de audio es la siguiente fase.

## Prueba de extremo a extremo por USB

1. Descomprime el ZIP. En Windows crea windows/tools/. Coloca ffmpeg.exe (build Windows con ddagrab y h264_qsv), mediamtx.exe (versión 1.x que use rtspTransports) y los archivos de platform-tools, incluido adb.exe y sus DLL, en esa carpeta; también se admiten herramientas ya instaladas en PATH. Conserva las licencias de los componentes. Fuentes oficiales: https://ffmpeg.org/download.html , https://github.com/bluenviron/mediamtx/releases , https://developer.android.com/tools/releases/platform-tools . No se incluyen binarios de terceros.
2. Compila el APK mediante el workflow de GitHub incluido, o abre android en Android Studio con JDK 17, SDK 35 y Gradle 8.9. En la terminal de Android Studio: gradle :app:assembleDebug si Gradle está instalado; también puedes generar el APK desde el IDE. Ruta: android/app/build/outputs/apk/debug/app-debug.apk. El proyecto no incluye Gradle Wrapper: Codex puede generarlo con gradle wrapper --gradle-version 8.9.
3. Instala el APK de depuración en tu Motorola. Activa depuración USB y autoriza únicamente tu laptop. Conecta un cable de datos. No abras una transmisión pública todavía.
4. En una terminal CMD dentro de windows, ejecuta INICIAR.cmd -Capture test -Software. Genera barras y un tono de prueba, sin capturar el escritorio. En Android pulsa Conectar. La dirección local ya está configurada. Debes ver la imagen y oír el tono. Pulsa Detener y Ctrl+C en Windows.
5. Ejecuta INICIAR.cmd para Desktop Duplication + Intel Quick Sync a 720p30. Abre primero un juego de prueba no sensible. La captura del escritorio incluye toda la pantalla seleccionada; evita mostrar datos privados. Si falla, conserva los registros antes de probar alternativas.
6. Si falla la captura D3D11, prueba INICIAR.cmd -Capture gdi. Es una ruta diagnóstica de mayor carga, no el motor definitivo. Si falla QSV, prueba el patrón INICIAR.cmd -Capture test -Software para aislar la red; no uses software como configuración de juego habitual.
7. Opcionales: -Monitor 1 (solo dup), -Height 1080, -Fps 60. Para enumerar entradas de audio DirectShow: ffmpeg -list_devices true -f dshow -i dummy. Usa -AudioDevice "nombre exacto" para un micrófono o una entrada Stereo Mix existente.
8. Para audio del sistema instala el artefacto multilike-audio-windows-x64 del workflow Core Windows en windows/tools/multilike-audio.exe. Ejecuta INICIAR.cmd -SystemAudio para capturar el audio de salida de Windows por WASAPI loopback; también puedes combinarlo con un micrófono mediante -SystemAudio -AudioDevice "nombre exacto". El audio se mezcla a AAC 48 kHz en el mismo flujo RTSP. Requiere un dispositivo de salida de Windows activo. La sincronía A/V y el rendimiento aún requieren pruebas con hardware real.
9. Si Ctrl+C no limpió el servidor, cierra únicamente el proceso mediamtx iniciado por esta prueba, y ejecuta adb reverse --remove tcp:8554. No abras puertos ni configures redirección del router.

## Primera salida RTMP desde Android (modo autónomo de laboratorio)

1. En la pantalla principal pulsa Abrir estudio RTMP y concede Cámara y Micrófono. El laboratorio prepara H.264/AAC mediante MediaCodec/RootEncoder en 1280×720 a 30 fps, si el dispositivo admite ese perfil. En Android 13 o superior se solicita además permiso de notificaciones para mostrar el control Detener en la bandeja; es opcional y rechazarlo no impide emitir, pero para detener desde el estudio tendrás que volver a la app.
2. Introduce el servidor de ingestión RTMP/RTMPS y la clave de transmisión en sus campos separados. La clave no se guarda en preferencias; permanece en memoria durante la sesión activa y el campo se limpia al salir del estudio. R8 retira las llamadas de android.util.Log de las bibliotecas en las variantes debug y release para evitar que objetos de comandos RTMP con el nombre de flujo (clave) lleguen a Logcat.
3. Pulsa Iniciar emisión. Usa primero una transmisión privada/no listada o un servidor de pruebas. La conexión activa indica que el servidor RTMP aceptó la sesión; confirma además la recepción en el panel del proveedor.
4. La iteración 0.4 mueve el motor de cámara, micrófono y RTMP a un servicio Android en primer plano, separado de la pantalla del estudio. Al iniciar la emisión aparece una notificación persistente con la acción Detener; al volver a la app, el estudio se enlaza de nuevo al servicio. Así se permite continuar la emisión al apagar la pantalla o cambiar temporalmente de aplicación. El comportamiento real en segundo plano, el retorno a la vista previa y la detención desde la notificación siguen pendientes de validación en el Motorola.
5. En la iteración 0.5, Capturar pantalla / juego abre el diálogo oficial de Android para compartir una app o toda la pantalla. El consentimiento se solicita en cada sesión; al aceptarlo, el servicio usa el tipo foreground mediaProjection y cambia la fuente del codificador RTMP de cámara a pantalla. Volver a cámara cambia la fuente sin reconstruir el flujo. Si Android o el usuario termina la proyección, la salida RTMP se detiene por privacidad. Cuando el estudio sigue visible se recupera solo la vista previa de cámara, sin volver a emitir; si estaba en segundo plano se liberan los recursos. Para compartir otra vez se requiere un consentimiento nuevo. En Android 10 o superior, MultiLike intenta mezclar audio interno del juego + micrófono mediante RootEncoder MixAudioSource. Si el juego bloquea AudioPlaybackCapture o el dispositivo rechaza el origen, se mantiene el micrófono y la captura de pantalla continúa. Android 9 o inferior usa solo el micrófono. El audio interno no está garantizado para todos los juegos/apps. No compartas pantallas con datos privados visibles.

Prueba local sin publicar: conecta el teléfono por USB con depuración autorizada y ejecuta windows/INICIAR-SERVIDOR-LOCAL.cmd. Este arranca MediaMTX sin lanzar captura de escritorio y crea los túneles ADB necesarios. En el estudio Android usa servidor rtmp://127.0.0.1:1935/live y clave test. El flujo queda en el path live/test; puedes abrir rtsp://127.0.0.1:8554/live/test en VLC en la PC para comprobar la recepción. Ambos listeners de MediaMTX quedan enlazados solo a 127.0.0.1, no a la red local ni a Internet. Cierra la ventana del servidor con Ctrl+C para detenerlo y quitar los túneles.

Este modo autónomo es una base secundaria, no el producto principal laptop → celular. La vista previa y composición multicapa de las fuentes de Windows, los controles independientes de volumen, la protección persistente de claves con Android Keystore, Dual Canvas y destinos simultáneos siguen pendientes.

## Diagnóstico

Comparar FPS del juego y CPU/GPU (incluye Video Encode) del Administrador de tareas antes y durante la captura. Registrar resolución, fps y velocidad que informa FFmpeg; Android informa decodificador y fotogramas descartados notificados por Media3. No son mediciones de latencia ni FPS de presentación Android. Para medir retraso, mostrar un cronómetro en Windows y fotografiar ambas pantallas a la vez. Conservar windows/logs/capture.log, server.log, server-error.log. No compartir claves ni ventanas sensibles.

## Arquitectura técnica en construcción

- **Windows:** agente de captura separado de su interfaz, enumeración de ventanas, cámaras, micrófonos y WASAPI; captura individual con aceleración disponible. El laboratorio usa FFmpeg/MediaMTX provisionales; su conversión D3D11→CPU→QSV implica copias y todavía no cumple la meta de consumo mínimo.
- **Android:** Kotlin, MediaCodec con superficies, EGL/OpenGL ES para composición, RootEncoder o cliente RTMP revisado. Media3 es receptor de diagnóstico, no el futuro motor de composición. Una escena maestra; más adelante, dos lienzos independientes con fuentes compartidas y encoder por perfil compatible.
- **Fuente de verdad:** Android guarda la escena y sus revisiones. Windows envía cambios de disponibilidad/captura por un canal autenticado separado del transporte A/V. Recursos locales importados se copian al teléfono. Si Windows se desconecta, conservar la escena y marcar sus fuentes sin señal; cerrar la interfaz no debe detener el capturador.
- No abrir puertos del router ni requerir servidor de nube. No publicar sin confirmación. No eludir permisos de plataformas.

## Estado verificable

La versión 0.8 superó :app:testDebugUnitTest, :app:assembleDebug con R8 y publicación del artefacto (Android lab APK, ejecución 50436997572, commit 5db3ca7). La validación Windows del mismo commit (Core Windows, ejecución 50436997622) validó sintaxis PowerShell y compiló el helper WASAPI x64. Esto no demuestra todavía funcionamiento físico en el Motorola ni captura estable en la laptop. Ver VALIDACION.md.
