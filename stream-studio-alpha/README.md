# MultiLike Studio — laboratorio 0.12


## Inicio rápido — primera versión instalable

Para preparar el flujo **laptop → Motorola → plataforma** sin instalar herramientas manualmente:

1. En Windows, abre la carpeta `stream-studio-alpha/windows` y haz doble clic en `SETUP.cmd`.
2. El instalador descarga FFmpeg, MediaMTX local y ADB; obtiene el helper WASAPI y el APK desde las últimas compilaciones aprobadas de esta rama. Si detecta exactamente un teléfono autorizado por USB, instala el APK automáticamente. Si no, deja el instalador en `windows/downloads/MultiLike-Studio.apk`.
3. Conecta el Motorola por un cable de datos, activa Depuración USB y acepta el mensaje de autorización. Si el APK quedó descargado, vuelve a ejecutar `SETUP.cmd`.
4. Haz doble clic en `INICIAR-SERVIDOR-LOCAL.cmd` y deja la ventana abierta mientras uses el estudio.
5. En el Motorola abre **MultiLike Studio → Fuentes de mi laptop → Actualizar fuentes y estados**. Inicia por separado una ventana/juego y las entradas de audio o cámara que vayas a usar; luego abre **Abrir escena**.

**Importante:** MediaMTX se ejecuta únicamente dentro de la laptop y enlazado a `127.0.0.1`; actúa como puente local de medios para el túnel USB. No se configura hosting, nube, servidor externo, puertos del router ni conexión Wi-Fi. La captura de ventanas/juegos usa WGC por defecto: puede seguir una ventana aunque quede detrás de otras y no exige maximizarla ni usar pantalla completa. La ventana debe permanecer abierta y no minimizada. Algunos juegos reducen o pausan sus fotogramas al perder el foco; activa su opción de ejecución en segundo plano si existe. WGC no garantiza captura de juegos en pantalla completa exclusiva. Antes de introducir una clave RTMP pública, confirma primero que la escena local se ve correctamente.

La primera preparación descarga FFmpeg y herramientas de Windows; en ejecuciones posteriores conserva los archivos ya instalados.

El flujo principal es **Laptop → Celular → Plataforma**. Windows captura por separado el juego/ventana, la webcam, el micrófono y el audio del sistema; el teléfono recibe esas señales, organiza las capas y es quien compone, mezcla y codifica el directo. La cámara del celular queda como modo opcional. En 0.12, el editor Android ya conecta hasta dos fuentes de vídeo RTSP a un compositor OpenGL/RootEncoder, incorpora el audio de laptop a un mezclador PCM estéreo con niveles independientes y permite iniciar/detener una salida RTMP/RTMPS desde el propio celular. La salida actual es un único destino por sesión; utiliza perfiles adaptativos 720p30 → 540p30 → 480p30 → 360p30 y reconexión acotada. El flujo usa USB + ADB reverse; el emparejamiento Wi-Fi aún no está implementado. La integración pasó CI, pero sigue pendiente la validación física de captura, sincronía, temperatura y estabilidad en el Motorola. No utiliza ZYNK, mapeo de teclado ni inyección en juegos.

## Flujo de producto objetivo

- **Laptop:** descubre y captura cada fuente por separado, y la ofrece al teléfono por una conexión local autenticada.
- **Celular:** permite seleccionar juego/ventana, cámara, micrófono y audio del sistema; ordena y transforma las capas; mezcla los volúmenes; compone la escena y codifica la salida final.
- **Transmisión:** el teléfono envía la escena terminada al destino RTMP. La laptop no debe obligar a usar una escena ya mezclada ni convertirse en la salida principal.
- **Sin nube obligatoria:** emparejamiento local por USB o red privada; nunca abrir puertos del router por defecto.

La especificación técnica y el orden de construcción están en ARQUITECTURA-PC-MOVIL.md.

## Catálogo local de fuentes Windows

El catálogo windows/FUENTES.ps1 devuelve ventanas activas, cámaras y micrófonos DirectShow y, si está instalado el helper, el audio de salida WASAPI. El agente windows/AGENTE-LOCAL.ps1 queda ligado a 127.0.0.1 y expone el catálogo, estado e inicio/parada por fuente; Android lo alcanza únicamente por el túnel USB ADB. Cada captura se publica a rtsp://127.0.0.1:8554/src-... con su propio identificador. El parser y el agente tienen pruebas automáticas en el workflow Core Windows.


## Control de fuentes desde el celular (0.10.0-lab)

1. Coloca `ffmpeg.exe` y `mediamtx.exe` en `windows/tools/` o asegúrate de que estén en PATH. El FFmpeg debe incluir DirectShow y `h264_qsv`. Para audio del sistema copia el artefacto `multilike-audio.exe` del workflow Core Windows en la misma carpeta. ADB/platform-tools también debe estar disponible.
2. Instala el APK 0.10.0-lab, conecta el Motorola por USB, activa Depuración USB y autoriza la laptop.
3. Ejecuta `windows/INICIAR-SERVIDOR-LOCAL.cmd`. Se inicia MediaMTX y el agente local; se crean túneles ADB para RTSP/RTMP y el control de fuentes. No se abre ningún puerto del router ni de la red Wi-Fi.
4. En el teléfono entra en **Fuentes de mi laptop**, pulsa **Actualizar fuentes y estados** y activa por separado el juego/ventana, la webcam, el micrófono o el audio del sistema.
5. Cada fuente tiene un flujo independiente: ventana/juego y webcam se codifican con Intel Quick Sync H.264; micrófono y WASAPI se convierten a AAC. Para ventanas y juegos se usa WGC: no necesita estar en primer plano ni a pantalla completa, pero no minimices la ventana.
6. El teléfono muestra el estado y la dirección RTSP de cada flujo. **Esta iteración todavía no reproduce esas señales en un lienzo multicapa ni las transmite como una escena final**: esa es la siguiente parte del motor Android. Detén las fuentes individualmente al terminar. Ctrl+C en Windows cierra el agente, MediaMTX y los túneles USB.


## Captura de juegos y ventanas con Windows Graphics Capture (WGC)

- El modo normal y recomendado es WGC: ejecuta el lanzador sin argumentos. El lanzador ya no ofrece GDI como modo de usuario para evitar que una prueba de juegos vuelva por error al capturador antiguo.
- WGC apunta al identificador HWND de la ventana elegida. Puede capturarla aunque otra ventana esté delante; no requiere que sea la ventana activa, maximizada ni pantalla completa. La ventana debe seguir abierta y no minimizada. Si el juego detiene o limita su renderizado al perder el foco, la captura no puede inventar fotogramas nuevos: activa la opción del propio juego para seguir renderizando en segundo plano, cuando exista.
- WGC no garantiza captura de juegos en pantalla completa exclusiva, porque ese modo puede omitir la composición de escritorio. Para juegos usa primero ventana o pantalla completa sin bordes. La captura de ventanas minimizadas no está soportada por esta ruta.
- Al iniciar WGC, Windows prueba si el escalado y el cambio de color pueden ejecutarse mediante Intel Quick Sync VPP; Android informa si esa optimización está disponible o si se usa el modo compatible. Esta ruta todavía copia fotogramas D3D11 a memoria CPU antes de Quick Sync: no es zero-copy y su rendimiento debe medirse en el equipo real.
- GDI permanece dentro del código solo como ruta heredada de diagnóstico; no se recomienda para juegos DirectX ni ventanas cubiertas. Para comprobar rendimiento compara FPS del juego, FPS capturados, velocidad de FFmpeg, temperatura y retraso.

## Emisión de escena laptop → celular (0.12.0-lab)


1. En Windows coloca FFmpeg, MediaMTX, ADB y el helper WASAPI en `windows/tools/` o en PATH. Ejecuta `windows/INICIAR-SERVIDOR-LOCAL.cmd`. El agente queda limitado a loopback y crea el túnel USB; no abre puertos en el router.
2. Conecta el Motorola por USB, activa Depuración USB y autoriza la laptop. En **Fuentes de mi laptop**, actualiza el catálogo y activa de forma independiente el juego/ventana, la webcam, el micrófono y el audio del sistema que vayas a usar.
3. Abre **Abrir escena**. El lienzo toma hasta dos vídeos RTSP: normalmente juego/ventana como fondo y webcam como PiP. Arrastra las capas, pellizca para cambiar tamaño y toca una capa para traerla al frente. La disposición se guarda localmente.
4. Cuando el micrófono y/o audio del sistema estén activos, aparecen sus controles de volumen independientes. El teléfono decodifica esas pistas a PCM estéreo de 48 kHz y las mezcla para la salida; si no activas una pista, la otra puede seguir funcionando.
5. Escribe el servidor RTMP/RTMPS y la clave en campos separados y pulsa **Iniciar directo**. El celular compone las superficies de vídeo mediante OpenGL/RootEncoder y envía esa escena al destino. La clave no se guarda en preferencias ni en el estado de la vista; se limpia del campo al iniciar. La notificación persistente y el botón del editor permiten detener la emisión.
6. Esta versión emite a **un destino RTMP por sesión**. El codificador prueba 720p30 y baja a 540p30, 480p30 o 360p30 si el dispositivo no prepara el perfil superior. Los errores transitorios de red tienen hasta cinco reintentos; errores de autenticación no se reintentan.
7. Para una primera prueba usa un destino privado/no listado o el servidor MediaMTX local: servidor `rtmp://127.0.0.1:1935/live`, clave `test`. Verifica la recepción en VLC desde la laptop antes de probar una plataforma pública.
8. Limitaciones actuales: máximo dos fuentes de vídeo, una sola salida, lienzo horizontal 16:9, sin Dual Canvas ni overlays avanzados. La vista previa del editor y el servicio de emisión pueden abrir decodificadores RTSP separados; el consumo real debe medirse y optimizarse en el Motorola. La captura WGC no admite ventanas minimizadas y no garantiza juegos en pantalla completa exclusiva; el rendimiento depende también de que el propio juego continúe renderizando al perder el foco.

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

El modo autónomo desde cámara/pantalla del teléfono es secundario y opcional; el flujo principal ya es laptop → celular → RTMP. Siguen pendientes Dual Canvas, overlays y recorte avanzados, varios destinos simultáneos, emparejamiento Wi-Fi y protección de credenciales con Android Keystore.

## Diagnóstico

Comparar FPS del juego y CPU/GPU (incluye Video Encode) del Administrador de tareas antes y durante la captura. Registrar resolución, fps y velocidad que informa FFmpeg; Android informa decodificador y fotogramas descartados notificados por Media3. No son mediciones de latencia ni FPS de presentación Android. Para medir retraso, mostrar un cronómetro en Windows y fotografiar ambas pantallas a la vez. Conservar windows/logs/capture.log, server.log, server-error.log. No compartir claves ni ventanas sensibles.

## Arquitectura técnica en construcción

- **Windows:** agente de captura separado de su interfaz, enumeración de ventanas, cámaras, micrófonos y WASAPI; captura individual con aceleración disponible. El laboratorio usa FFmpeg/MediaMTX provisionales; su conversión D3D11→CPU→QSV implica copias y todavía no cumple la meta de consumo mínimo.
- **Android:** Kotlin, MediaCodec, EGL/OpenGL ES y RootEncoder. Media3 decodifica las fuentes RTSP de laptop y entrega sus superficies a filtros GL que componen la salida RTMP. Las pistas de audio laptop se decodifican a PCM estéreo 48 kHz y se mezclan con ganancias independientes. La salida actual es una escena horizontal 16:9 y un destino RTMP; Dual Canvas y fan-out a varios destinos son fases posteriores.
- **Fuente de verdad:** Android guarda la escena y sus revisiones. Windows envía cambios de disponibilidad/captura por un canal autenticado separado del transporte A/V. Recursos locales importados se copian al teléfono. Si Windows se desconecta, conservar la escena y marcar sus fuentes sin señal; cerrar la interfaz no debe detener el capturador.
- No abrir puertos del router ni requerir servidor de nube. No publicar sin confirmación. No eludir permisos de plataformas.

## Estado verificable

La versión 0.12.0-lab superó :app:testDebugUnitTest, :app:assembleDebug con R8 y publicación del artefacto (Android lab APK, ejecución 50442262421, commit 3afae328). El ZIP del artefacto mide 3,443,023 bytes (SHA-256 af4b61a15e94901c6673fbbe1700e77359db5f7f620a2f56704a1bea4a59b357); el APK interno mide 3,745,456 bytes (SHA-256 82a8987761b9cb6e867edf1d960952edd693c56139159926031df7dc1c89093b). La compilación no demuestra todavía funcionamiento físico en el Motorola ni captura estable en la laptop. Ver VALIDACION.md.
