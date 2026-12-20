# Validación de esta entrega

Ejecutado en Linux: FFmpeg generó un clip sintético de 2 segundos con H.264 (1280×720, 30 fps) y AAC (48 kHz); ffprobe verificó los streams. YAML de configuración y workflow y XML del manifiesto se analizaron sintácticamente. La prueba de FFmpeg usó libx264 local, no QSV ni RTSP.

Verificado por GitHub Actions:
- Android lab APK, ejecución 50379029441, commit bb1e29d: tests unitarios, assembleDebug y publicación del artefacto completados correctamente.
- Core Windows, ejecución 50379029352, mismo commit: validación PowerShell, compilación CMake x64 del helper WASAPI y publicación del artefacto completadas correctamente.
- Android lab APK 0.5, ejecución 50384834318, commit 781bbdc: tests unitarios, assembleDebug con R8 y artefacto completados correctamente.
- Android lab APK 0.6, ejecución 50385703681, commit c4811b8: tests unitarios, assembleDebug con R8 y artefacto completados correctamente.
- Android lab APK 0.7, ejecución 50388019066, commit 5c28edc: tests unitarios, assembleDebug con R8 y artefacto completados correctamente.
- Android lab APK 0.8, ejecución 50436997572, commit 5db3ca7: tests unitarios, assembleDebug con R8 y artefacto completados correctamente.
- Core Windows, ejecución 50436997622, mismo commit 5db3ca7: sintaxis PowerShell y compilación del helper WASAPI x64 completadas correctamente.

Pendiente de validar físicamente: instalar/ejecutar el APK en Motorola, permisos/preview de cámara y micrófono, emisión RTMP por túnel ADB hacia MediaMTX y recepción VLC por RTSP, WASAPI con un dispositivo de salida real, Desktop Duplication, QSV en el i5/UHD 620, sincronización A/V, reconexión, segundo plano y carga térmica. No se han medido latencia, FPS sostenidos ni temperatura en el dispositivo.

## 0.2
- Probado en Linux: MediaMTX 1.12.3 con este mediamtx.yml recibe y entrega H.264 720p + AAC 48 kHz por RTSP (libx264).
- Sin probar: SETUP.ps1 en Windows, instalación del APK en el Motorola, buffer corto y estabilidad de reproducción en el dispositivo.

## Audio de sistema (rama studio/core-engine)
- FFmpeg recibe PCM s16le estéreo a 48 kHz desde el helper WASAPI por stdin; opción para mezclarlo con un micrófono DirectShow y codificar una pista AAC.
- CI valida sintaxis PowerShell y compila el helper nativo. Pendiente: captura WASAPI real, sincronía A/V, recepción en Motorola y medición prolongada.

## 0.4 — servicio de emisión Android
- Añadido RtmpCameraStreamService: el servicio posee RootEncoder, cámara y micrófono; la Activity se enlaza al servicio.
- Declarados los permisos foreground camera/microphone. La notificación ofrece una acción Detener sin incluir clave RTMP.
- Versión Android 0.4.0-lab (versionCode 4).
- CI 50382692964 pasó tests, assembleDebug con R8 y artefacto. Prueba física de fondo, parada y red pendiente.

## 0.5 — captura de pantalla/juego Android
- MediaProjection pide consentimiento por sesión y conecta ScreenSource a la salida RTMP.
- Si se revoca, la emisión se detiene por privacidad; no cambia automáticamente a cámara.
- Versión 0.5.0-lab (versionCode 5). CI 50384834318 pasó. Pruebas físicas pendientes.

## 0.6 — mezcla de audio Android
- Android 10+ intenta mezclar audio interno de aplicaciones permitidas con micrófono mediante MixAudioSource.
- Si el juego bloquea AudioPlaybackCapture, se conserva micrófono y vídeo.
- Versión 0.6.0-lab (versionCode 6). CI 50385703681 pasó.
- APK verificado, SHA-256 2b61baa3dbed9dd224f326b1f5d3e6202b4ea83ae1c58bb4426a26ed1c7859b8. Pruebas de mezcla en Motorola pendientes.

## 0.7 — reconexión RTMP
- Hasta cinco reintentos; espera 1, 2, 4, 8 y 8 segundos. No reintenta errores de autenticación/publicación ni parada manual.
- Parada de usuario y revocación MediaProjection desactivan reintentos.
- Versión 0.7.0-lab (versionCode 7). CI 50388019066 pasó.
- APK verificado, SHA-256 d15e8acac8780fd081b992b1f5d3e6202b4ea83ae1c58bb4426a26ed1c7859b8. Pruebas de desconexión en Motorola pendientes.

## 0.8 — perfiles de vídeo con fallback automático
- El servicio prueba perfiles H.264 720p30 / 2.5 Mbps, 540p30 / 1.6 Mbps, 480p30 / 1.0 Mbps y 360p30 / 700 kbps; conserva el primer perfil cuya preparación tiene éxito.
- Cada intento fallido libera su encoder antes del siguiente. La política tiene pruebas unitarias de orden, dimensiones pares y bitrate descendente.
- Versión 0.8.0-lab (versionCode 8). Android CI 50436997572 pasó tests, assembleDebug con R8 y artefacto. Core Windows 50436997622 pasó sintaxis y compilación.
- Pendiente: validar en el Motorola perfil elegido, estabilidad 10–20 min, temperatura, orientación y cambio de fuente. La compilación no demuestra funcionamiento físico.

## Catálogo de fuentes Windows — primer bloque del flujo laptop → celular
- El catálogo local enumera ventanas con título, proceso e ID de sesión; enumera cámaras y micrófonos DirectShow; añade audio del sistema cuando está instalado el helper WASAPI.
- Los dispositivos tienen IDs deterministas derivados de tipo, backend y nombre. Las ventanas usan proceso + handle, por lo que el ID solo es estable durante esa sesión.
- Añadidas pruebas reproducibles del parser para cámaras/micrófonos, duplicados, tipos de medio e IDs.
- El catálogo solo descubre fuentes: todavía no inicia capturas, no expone un servidor de control ni envía medios al teléfono. La selección remota, los flujos separados y el compositor Android siguen pendientes.
- CI del nuevo catálogo pendiente. No hay validación de hardware real ni de captura independiente en esta iteración.


## 0.9.0-lab — catálogo de laptop en Android
- Android incorpora una pantalla que consulta el agente Windows por el túnel ADB, valida el esquema 2 y agrupa ventanas/juegos, cámaras, micrófonos y audio del sistema.
- Tests Android del parser cubren los cuatro tipos, IDs repetidos y versión de esquema no compatible.
- Android CI 50438257657, commit 3ee7033, pasó tests unitarios, assembleDebug con R8 y publicación del APK.
- Pendiente en esta iteración: pruebas físicas por USB y enumeración de dispositivos reales.

## 0.10.0-lab — captura independiente desde el teléfono
- Agente Windows loopback-only: GET /v1/health, GET /v1/sources, GET /v1/streams, POST /v1/source/start y POST /v1/source/stop. El acceso desde Android se limita al túnel USB ADB autorizado; no hay listener LAN ni apertura de router.
- Captura por proceso independiente y RTSP path por fuente: GDI window capture + h264_qsv para ventanas, DirectShow + h264_qsv para webcam, DirectShow → AAC para micrófono y WASAPI helper PCM → AAC para audio del sistema.
- Android muestra estado de cada fuente y controles individuales para iniciar/detener. Los comandos de captura y el estado se procesan en un worker de red fuera del hilo UI.
- Windows Core CI 50438901464, commit e1fa636, pasó validación de sintaxis, pruebas de catálogo DirectShow, integración HTTP del agente, pruebas de construcción de comandos RTSP independientes y compilación del helper WASAPI x64.
- No se ha validado captura real de ventana/cámara/micrófono, QSV, WASAPI, recepción RTSP en Motorola ni carga sostenida. El agente confirma que el proceso worker sigue vivo, no que el flujo esté decodificándose correctamente en Android.
- La previsualización simultánea, el compositor de capas EGL/OpenGL ES, mezcla de audio en Android, salida RTMP de la escena y controles de volumen siguen pendientes. No confundir el RTMP autónomo desde Android con el flujo principal laptop → celular.


## 0.11.0-lab — previsualización y distribución de capas Android
- Añadido SceneEditorActivity con Media3 RTSP por TCP para hasta dos fuentes de vídeo activas desde laptop.
- La ventana/juego se usa como fondo inicial y la webcam como PiP; capas arrastrables, cambio de tamaño con pellizco, toque para traer al frente y persistencia local de posición/tamaño/orden.
- El audio activo (micrófono y sistema) se enumera aparte. No hay mezcla de estas pistas ni salida RTMP del lienzo en esta iteración.
- SceneLayoutPolicy y tests cubren valores por defecto y límites del lienzo.
- Android CI 50440008872, commit 011a0d0, pasó testDebugUnitTest, assembleDebug con R8 y publicación del artefacto studio-lab-apk (3,385,168 bytes dentro del ZIP; APK verificado con SHA-256 eefab59b94cec2fe223f2fea7b8b54b3fde3ae023577c9b771f4b1f0cd5be93d). El ZIP del artefacto fue verificado con SHA-256 13d50ab5329db709e6ee82cc38ce5fd422a72b4cbab644a1a22f29b00a5c5616.
- Dependencias Maven incluyen un espejo de Maven Central en Google Cloud Storage como origen adicional, con Maven Central oficial como fallback, para reducir fallos HTTP 429 observados en CI.
- Pendiente: validar preview RTSP real por USB y medir decodificación/temperatura en Motorola. La compilación CI tampoco sustituye la prueba en hardware.

## 0.12.0-lab — compositor y emisión RTMP de escena laptop → celular
- El flujo principal queda conectado de extremo a extremo a nivel de software: Windows publica fuentes independientes por RTSP; Android previsualiza y organiza hasta dos capas de vídeo, compone superficies GL con RootEncoder y envía la escena desde el teléfono a un destino RTMP/RTMPS.
- `SceneSurfaceLayer.java` sirve de puente al filtro `SurfaceFilterRender` de RootEncoder. Media3 decodifica las señales de vídeo RTSP y entrega sus superficies al compositor; el lienzo de salida actual es horizontal 16:9.
- `LaptopRtspAudioReceiver` decodifica micrófono y audio de sistema a PCM estéreo 48 kHz. `PcmMixAudioSource` mezcla las pistas y aplica volúmenes independientes; el editor ofrece sliders por canal.
- `SceneBroadcastService` mantiene el codificador en primer plano, informa el estado al editor y a la notificación, permite detener desde ambos, aplica reconexión acotada y guarda solo estado no sensible. El servidor y la clave se introducen por separado; la clave no se persiste ni se incluye en el estado.
- La salida intenta perfiles 720p30 / 2.5 Mbps, 540p30 / 1.6 Mbps, 480p30 / 1.0 Mbps y 360p30 / 700 kbps. Esta entrega admite un único destino RTMP/RTMPS por sesión y un máximo de dos fuentes de vídeo.
- Android CI 50442262421, commit `3afae328cce9a6ee3e4b8e19ff1c446cbf916e4a`, pasó `:app:testDebugUnitTest`, `:app:assembleDebug` con R8 y publicación del artefacto `studio-lab-apk`.
- Artefacto ZIP: 3,443,023 bytes; SHA-256 `af4b61a15e94901c6673fbbe1700e77359db5f7f620a2f56704a1bea4a59b357`. APK interno: 3,745,456 bytes; SHA-256 `82a8987761b9cb6e867edf1d960952edd693c56139159926031df7dc1c89093b`.
- **Pendiente de validación física**: conectar el Motorola por USB, comprobar las fuentes reales de juego/webcam/micrófono/WASAPI, confirmar recepción RTSP, emitir a un destino privado, medir sincronía A/V, FPS, latencia, temperatura y estabilidad prolongada. CI verifica código y empaquetado; no sustituye la prueba en hardware.
- También pendientes: reducir la decodificación duplicada entre la vista previa y el servicio de emisión; Windows Graphics Capture/D3D11 en lugar de GDI provisional; varios destinos simultáneos; Dual Canvas; overlays/recorte avanzados; pairing Wi-Fi autenticado y Android Keystore.


## Biblioteca de escenas local — commit 0a23630794b94c96e94826b56af4a637d092868f
- Añadida biblioteca con hasta 12 escenas nombradas y almacenamiento local versionado. Acciones: guardar escena actual, listar, cargar, actualizar y eliminar con confirmación cuando corresponde.
- Cada preset conserva las capas de vídeo y sus IDs/tipos de fuente, orden, posición, tamaño, bloqueo, visibilidad, opacidad, rotación, zoom/pan de recorte y niveles de micrófono/audio del sistema.
- Resolución de fuentes: primero ID + tipo exactos; como alternativa, vínculo por tipo únicamente si hay una sola fuente guardada y una sola activa de ese tipo. No activa publishers detenidos ni escoge arbitrariamente entre fuentes ambiguas.
- La carga aplica las transformaciones a la previsualización y, cuando una emisión está activa, envía los cambios de capa y volúmenes al servicio. La carga registra un paso en el historial de transformaciones. La restauración de la última disposición del editor sigue funcionando separadamente.
- Pruebas unitarias añadidas para serialización completa, límites y normalización de nombres, colisiones, máximo de presets, datos corruptos/versiones desconocidas, clamp de geometría, resolución por ID y fallback no ambiguo, y eliminación individual.
- GitHub Actions Android validation: ejecución [50533024205](https://github.com/ClipForgeAIEditorPro/MultiLike-Studio/actions/runs/50533024205), commit `0a23630794b94c96e94826b56af4a637d092868f`: `:app:testDebugUnitTest` y `:app:assembleDebug` finalizaron correctamente; registro `BUILD SUCCESSFUL in 1m 19s` (37 tareas ejecutadas). El workflow ejecuta compilación interna y pruebas, pero no sube artefactos; la lista de artefactos de esta ejecución está vacía.
- R8 mostró avisos no bloqueantes al leer metadatos Kotlin durante `minifyDebugWithR8`; no impidieron compilar, probar ni empaquetar el build de CI. Revisar antes de establecer el empaquetado Release definitivo.
- **Pendiente de aceptación física:** probar en el Motorola Edge 50 Fusion el guardado/carga/actualización/eliminación, persistencia tras cerrar/reabrir, vínculo de fuente tras reiniciar Windows, deshacer/rehacer la carga y cambios de encuadre/volumen durante una emisión. No se ha probado en el teléfono ni se ha entregado APK.


## Dual Canvas — contrato de formatos y enrutamiento (commit baf1db3b45738c10c9de94f7c86af5f215839234)
- Añadido `SceneCanvasProfile`: horizontal 16:9 (1280×720) y vertical 9:16 (720×1280).
- Los destinos RTMP/RTMPS declaran su formato; la política los agrupa por lienzo y exige un grupo de codificación coherente para cada formato.
- Añadidos perfiles H.264 verticales con fallback de resolución/bitrate y pruebas para dimensiones pares, orden de calidad y retrocompatibilidad horizontal.
- El servicio actual conserva el único compositor horizontal y rechaza formatos verticales o mezclados antes de inicializar el encoder. Esto evita emitir un canvas equivocado; **todavía no implementa dos salidas en directo**.
- GitHub Actions Android validation: ejecución [50535034396](https://github.com/ClipForgeAIEditorPro/MultiLike-Studio/actions/runs/50535034396), commit `baf1db3b45738c10c9de94f7c86af5f215839234`: `:app:testDebugUnitTest` y `:app:assembleDebug` completados; registro `BUILD SUCCESSFUL in 1m 37s` (37 tareas ejecutadas). Job `unit-tests-and-build` aprobado.
- R8 emitió avisos no bloqueantes de metadatos Kotlin; siguen pendientes de evaluación antes de fijar la herramienta de ofuscación para Release.
- No se publicó artefacto APK en esta ejecución. No se instaló ni probó en el Motorola Edge 50 Fusion.
- Pendiente para Dual Canvas real: dos compositores GL, dos encoders, fan-out PCM con timestamps comunes, transformación independiente por lienzo, preview/editor de ambos formatos y medición térmica/FPS.


## PCM fan-out — estabilización de reloj y ciclo de suscriptores (commit 0bc8efff300a72b71f47e0acd07910e515f565d4)
- La mezcla se consume una sola vez por intervalo y cada encoder recibe una copia de PCM independiente con el mismo timestamp.
- Reloj de timestamps inyectable para pruebas locales; producción mantiene el reloj monotónico de RootEncoder.
- El bus borra audio residual al conectar el primer suscriptor y detiene su tarea programada y limpia las colas al desconectarse el último. Evita reproducir PCM antiguo en reconexiones y no deja el hilo de mezcla trabajando sin receptores.
- Las pruebas verifican entrega sincronizada a dos receptores, aislamiento de buffers y continuidad del segundo receptor cuando se detiene el primero.
- GitHub Actions: [ejecución 50536693868](https://github.com/ClipForgeAIEditorPro/MultiLike-Studio/actions/runs/50536693868), commit `0bc8efff300a72b71f47e0acd07910e515f565d4`: `:app:testDebugUnitTest` y `:app:assembleDebug` completados; `BUILD SUCCESSFUL in 1m 56s`, 37 tareas ejecutadas.
- **Límite actual:** el bus PCM ya existe, pero todavía no está conectado a dos instancias de encoder en `SceneBroadcastService`. Dual Canvas de emisión sigue pendiente. Sin prueba física de Motorola Edge 50 Fusion; no se publicó APK.


## Dual Canvas — composiciones persistentes e independientes (commit db3f7e4c97d826e0c35a3d2d5cca67f513816a71)
- Cada preset almacena dos objetos `SceneCanvasComposition`: horizontal 16:9 y vertical 9:16. Cada capa tiene coordenadas normalizadas a su propio lienzo, tamaño, z-order, bloqueo, visibilidad, opacidad, rotación, proporción de fuente y crop.
- Defaults: composición horizontal deriva de la disposición 16:9 existente. La vertical arranca con la fuente de ventana/juego llenando 9:16 y, si existe otra fuente, la webcam en PiP superior derecho manteniendo su proporción 16:9.
- La biblioteca sube a esquema v2. Las escenas v1 se migran al leerlas y se generan ambas composiciones sin perder la disposición horizontal guardada.
- Al actualizar un preset, la composición vertical se conserva. Los IDs se resuelven primero por ID+tipo exacto y luego por tipo únicamente si la correspondencia es 1:1; una fuente nueva ambigua recibe un layout predeterminado y nunca hereda el ID incorrecto.
- Corregida la proporción física de capas giradas antes del crop; los límites del frame ya incluyen la rotación y no deben invertirse otra vez.
- Pruebas cubren round-trip de esquema v2, migración v1, independencia horizontal/vertical, preservación del lienzo vertical al actualizar horizontal, sustitución de IDs, correspondencia ambigua y crop/rotación.
- GitHub Actions Android validation: [ejecución 50537478664](https://github.com/ClipForgeAIEditorPro/MultiLike-Studio/actions/runs/50537478664), commit `db3f7e4c97d826e0c35a3d2d5cca67f513816a71`: `:app:testDebugUnitTest` y `:app:assembleDebug` completados; `BUILD SUCCESSFUL in 1m 16s`, 37 tareas ejecutadas.
- **Alcance pendiente:** el modelo y la persistencia están implementados, pero el selector/edición vertical aún no está conectado a la interfaz ni a un pipeline real de salida 9:16. El servicio sigue rechazando formatos verticales/mixtos hasta disponer de dos compositores/encoders. No hay prueba física en Motorola ni APK Release.



## Dual Canvas — pipelines independientes, selector y editor vertical (rama `studio/core-engine`)
- Integrado en `SceneBroadcastService` un conjunto de pipelines independientes: una instancia `StreamBase`/GL/encoder para horizontal y otra para vertical. Los destinos de un mismo formato comparten su salida codificada; los destinos de formatos distintos no comparten compositor.
- La mezcla de audio se mantiene en `PcmMixAudioBus`; cada encoder se conecta mediante su propio `PcmFanOutAudioSource`. La mezcla se entrega una sola vez por intervalo y se distribuye con timestamps comunes y buffers independientes.
- La inicialización de dos lienzos intenta el mismo escalón de calidad en ambos perfiles. Si no se preparan todos los encoders, libera los parciales y desciende al siguiente perfil; cada grupo mantiene su estado y fallo aislados.
- La interfaz permite elegir el formato del destino principal. Cada destino adicional puede heredar el formato o declarar `|horizontal` / `|vertical`. El monitor de salida adopta el formato del primer destino.
- Añadido editor vertical 9:16 independiente con selector de capa, vista esquemática, controles de posición, ancho/alto, opacidad, giro, visibilidad, bloqueo y recorte/zoom/pan. Su composición se persiste en la biblioteca de escenas y viaja al servicio sin sobrescribir la horizontal. La vista del editor es esquemática, no una reproducción del vídeo en el cuadro de configuración.
- Cuando la emisión es vertical, los manejadores y controles horizontales en directo no se reutilizan ni alteran la composición vertical; la distribución vertical se configura antes de empezar el directo.
- Pruebas de política verifican el agrupamiento de perfiles, el agrupamiento separado horizontal/vertical, el rechazo de grupos de codificación incompatibles y la conservación del orden del destino principal. Las pruebas existentes de presets cubren migración v1/v2, round-trip, geometría independiente y preservación vertical.
- GitHub Actions Android validation: [50539379529](https://github.com/ClipForgeAIEditorPro/MultiLike-Studio/actions/runs/50539379529) pasó tras integrar los pipelines; [50539947000](https://github.com/ClipForgeAIEditorPro/MultiLike-Studio/actions/runs/50539947000) pasó tras corregir el editor vertical; [50540308753](https://github.com/ClipForgeAIEditorPro/MultiLike-Studio/actions/runs/50540308753) pasó con el monitor sensible al formato; [50540708029](https://github.com/ClipForgeAIEditorPro/MultiLike-Studio/actions/runs/50540708029) pasó con la protección de edición horizontal al emitir en vertical. Las ejecuciones incluyen `:app:testDebugUnitTest` y `:app:assembleDebug`.
- **Coste conocido que requiere medición:** RootEncoder 2.8.2 no proporciona una ruta segura de composición EGL compartida entre sus dos `StreamBase`. Por eso los RTSP de vídeo se decodifican por separado en cada perfil; con dos fuentes activas y dos formatos podrían existir hasta cuatro decodificadores Media3 y dos encoders. Los escalones de fallback reducen resolución/bitrate, pero no prueban que el Edge 50 Fusion sostenga la carga.
- **Pendiente de hardware y entrega:** no se ha realizado una emisión física desde el Motorola Edge 50 Fusion. Faltan prueba privada de 30–60 minutos, sincronía audio/vídeo, FPS, latencia, memoria, temperatura, fallos y reconexión. No se ha generado ni publicado una APK Release firmada; la CI de esta etapa valida tests y compilación, no una prueba en el teléfono.



## Protección de credenciales RTMP
- Los clientes RootEncoder del modo RTMP autónomo y del adaptador multistream tienen desactivados sus logs internos, porque el destino puede incluir la clave privada en la URL.
- Las claves no se guardan en SharedPreferences ni en la biblioteca de escenas. Los campos de clave principal y destinos adicionales se limpian cuando el servicio recibe la orden de inicio, en los caminos de error y al salir de la pantalla.
- Los callbacks de conexión usan mensajes genéricos; no muestran ni registran la URL del destino ni el texto sin filtrar del proveedor.
- La protección criptográfica con Android Keystore sigue siendo requisito si se implementa persistencia futura de destinos/credenciales; no se declara implementada mientras las claves no se almacenen.

## Diagnóstico de rendimiento Dual Canvas — rama `studio/core-engine`
- Añadido panel de diagnóstico que se actualiza cada 3 segundos durante la emisión y se detiene al cerrar los pipelines. No muestra endpoints, claves ni URLs privadas.
- Por cada lienzo muestra resolución y FPS objetivo, FPS de salida informados por el callback de RootEncoder, bitrate actual cuando el motor lo reporta y número de decodificadores RTSP activos. Los FPS de salida corresponden a cuadros producidos por el encoder/entregados al camino de emisión de RootEncoder; no certifican la recepción en el servidor remoto.
- Por cada fuente muestra codec/decodificador seleccionado, tamaño de vídeo, frames descartados, tiempo de inicialización del decodificador, tiempo hasta el primer frame, offset medio de procesamiento y errores de códec.
- A nivel del dispositivo/proceso muestra RAM libre del sistema, PSS atribuido a la app, CPU aproximada del proceso normalizada por núcleos disponibles y estado térmico Android. El CPU reportado es solo de MultiLike Studio, no del sistema entero.
- El valor de FPS de salida pasa a N/D si el callback no se actualiza durante 5 segundos, para no mantener un valor viejo durante una caída.
- Tests verifican el formato de reporte, la diferencia entre FPS objetivo y FPS RootEncoder, bitrate actual, frames descartados, latencia de procesamiento, estado térmico, campos de RAM/CPU y normalización/clamp del porcentaje de CPU.
- GitHub Actions: [50542583805](https://github.com/ClipForgeAIEditorPro/MultiLike-Studio/actions/runs/50542583805) aprobó instrumentación Media3/Android; [50542993036](https://github.com/ClipForgeAIEditorPro/MultiLike-Studio/actions/runs/50542993036) aprobó medición de FPS RootEncoder 2.8.2; [50543354580](https://github.com/ClipForgeAIEditorPro/MultiLike-Studio/actions/runs/50543354580) aprobó métricas PSS/CPU de proceso. Las ejecuciones corrieron `:app:testDebugUnitTest` y `:app:assembleDebug`.
- **Pendiente de hardware:** medir desde el Motorola Edge 50 Fusion una emisión privada de 30–60 minutos con ambos lienzos, comparar los contadores, FPS, RAM, CPU, temperatura, A/V y reconexiones. Los valores de CI son pruebas automatizadas, no mediciones del teléfono.



## Recomendación de rendimiento Dual Canvas
- El contador de cuadros descartados ahora muestra el total acumulado y el incremento durante cada ventana de diagnóstico de 3 segundos.
- Añadida una política de recomendaciones informativas, sin cambios automáticos de perfil durante una emisión: detención por térmica crítica/emergencia; bajar carga por térmica severa o memoria baja; revisar encoder si FPS de salida cae por debajo del 80% del objetivo; revisar decodificación si se descartan 8 o más cuadros por fuente en la ventana de 3 segundos; revisar CPU si el proceso MultiLike supera el 70% normalizado.
- La política prioriza la seguridad térmica y la presión de memoria antes de sugerir cambios de encoder o decodificación. No reinicia ni modifica una transmisión activa.
- Pruebas unitarias cubren cada umbral, prioridad y el contador de cuadros por ventana.
- Los umbrales son heurísticas conservadoras para orientar la prueba; deben ajustarse con registros del Edge 50 Fusion, no se consideran calibrados para ese equipo hasta completar la prueba física.



## Registro exportable de aceptación de rendimiento
- El servicio conserva en almacenamiento privado de la app hasta 1.200 muestras cada 3 segundos (aproximadamente 60 minutos por sesión). El historial continúa acumulándose aunque la Activity salga de primer plano; el registro no contiene claves RTMP ni URLs de fuentes.
- Un botón `Compartir registro de prueba` abre el selector de Android y comparte el historial como archivo de texto mediante FileProvider con permiso temporal de lectura; el registro largo no pasa por Binder ni por el portapapeles.
- La escritura se ejecuta en una cola serial de baja prioridad, fuera del hilo principal del servicio. Cada muestra se añade en una sola operación de archivo; la aplicación no realiza escrituras periódicas de historial en el hilo que coordina la emisión.
- Las muestras permanecen en un archivo privado `.pending` durante la sesión. Al detenerse, la cola termina las escrituras y publica el archivo final mediante movimiento atómico cuando el sistema de archivos lo permite; el botón de compartir solo se habilita cuando el registro final está disponible.
- Cada nueva sesión comienza con un archivo de registro vacío. El historial está limitado a una sesión y no crece indefinidamente.
- Las pruebas verifican límite de muestras, comienzo limpio de nueva sesión y respuesta cuando no hay una sesión registrada.
- La recomendación de rendimiento indica explícitamente cuando no hay emisión activa, en lugar de declarar la carga estable sin salidas.


## Estado de fuente detenida por falta de medios — 2026-12-19
- Corregido un caso de control: un worker Windows que seguía vivo pero dejaba de producir métricas pasaba a informarse como `starting` indefinidamente. Android lo mostraba como detenido y ofrecía iniciar otra vez; el agente rechazaba ese segundo inicio porque el proceso anterior seguía abierto.
- El agente ahora distingue `active` (salida reciente), `starting` (ventana inicial de hasta 8 segundos), `stalled` (proceso vivo sin salida reciente tras la ventana inicial) y `failed` (proceso terminado).
- Android mantiene el botón **Detener fuente** para estados `starting` y `stalled`, muestra una advertencia de falta de señal y no habilita el editor de escena con una fuente degradada. Así se puede liberar el worker sin intentar iniciar un duplicado.
- Validación automatizada: el workflow Windows debe confirmar sintaxis PowerShell, integración del agente y compilación de helpers nativos. Esta modificación no demuestra captura real ni reconexión física; queda pendiente prueba con ventana/juego real y caída inducida de FFmpeg/WGC.


## Estado de fuente — política determinista y pruebas de transición — 2026-12-19
- Extraída la decisión de estado del worker a `Get-MultiLikeSourceState`, con precedencia explícita: proceso terminado → `failed`; medios recientes → `active`; dentro de la gracia inicial → `starting`; proceso vivo sin medios tras la gracia → `stalled`.
- Añadidas pruebas de integración para los cuatro casos, incluyendo la transición de worker silencioso después de la ventana de inicio. Esto verifica la política sin depender de tiempos reales de captura.
- La prueba no simula WGC ni garantiza que el juego siga entregando fotogramas; la aceptación de captura real y de recuperación tras pérdida de señal sigue pendiente en Windows físico y Motorola.


## Ventana de inicio WGC y política de estado — 2026-12-19
- Ampliada la ventana de espera del agente Windows de 7 a 15 segundos para no matar una fuente durante la inicialización WGC o la llegada del primer fotograma. El timeout de lectura se amplía a 20 segundos únicamente en la petición Android de inicio de fuente; las demás peticiones mantienen 10 segundos.
- La decisión `active/starting/stalled/failed` se extrae a una función determinista y se prueba con cuatro casos. La prueba de integración verifica la invocación desde el agente y la ventana de inicio de 15 segundos.
- Validación CI en curso al registrar este bloque. La ventana mayor reduce falsos fallos de arranque, pero no resuelve ventanas minimizadas ni garantiza que un juego siga renderizando cuando pierde el foco.

## Entrega de laboratorio y paquete de instalación — 2026-12-20
- Android CI [50561418109](https://github.com/ClipForgeAIEditorPro/MultiLike-Studio/actions/runs/50561418109), commit `68409226590f0f8fdcec2f0895ef09ed0c11d8e8`: pasaron `:app:testDebugUnitTest`, `:app:assembleDebug` y `:app:assembleRelease` minificada. El workflow publicó `app-debug.apk` (4,188,551 bytes) y `SHA256SUMS.txt`; SHA-256 del APK: `32b7a9c9b76f5702b16925abcf990159c4ec88a3d7273eb8e39132798b9b5180`. El APK es una compilación debug firmada para pruebas, no una release firmada para producción. La salida Release minificada se conserva como `app-release-unsigned.apk` en el artefacto de CI.
- Windows Core CI [50561681397](https://github.com/ClipForgeAIEditorPro/MultiLike-Studio/actions/runs/50561681397), commit `99a68c130af9525e6487cd658a968404e7ddfe60`: pasaron sintaxis PowerShell, catálogo, integración HTTP del agente, construcción de comandos, configuración/diagnóstico MediaMTX, compilación WASAPI x64 y compilación WGC x64. Se publicaron los auxiliares y scripts del runtime, incluido `SETUP.cmd`, y el ZIP completo `MultiLike-Studio-Windows-setup.zip` (67,001 bytes), con `SETUP.cmd` en la raíz.
- El instalador Windows descarga y actualiza el APK de laboratorio y su checksum, verifica SHA-256 antes de instalar y utiliza `adb install -r` cuando detecta exactamente un dispositivo autorizado. No ejecuta `adb uninstall`; si Android rechaza una actualización por firma incompatible, el instalador se detiene y conserva la aplicación/datos que ya estaban instalados. Para cambiar a una firma distinta se requiere una decisión manual y respaldo previo.
- WGC captura una ventana aunque quede cubierta por otras ventanas; no debe minimizarse, porque Windows no garantiza que una ventana minimizada siga entregando fotogramas. Para juegos, usar modo ventana sin bordes y mantener la ventana abierta. Algunos juegos pueden limitar el renderizado cuando pierden foco.
- **Aceptación física aún pendiente:** instalar/abrir en el Motorola Edge 50 Fusion, conectar por USB con depuración autorizada, confirmar que la captura del juego no necesita estar en primer plano, verificar RTSP/RTMP, audio de sistema y micrófono, probar escenas y ambos lienzos, y medir FPS reales, latencia, sincronía A/V, memoria, temperatura y estabilidad durante 30–60 minutos. CI valida compilación, pruebas automatizadas y empaquetado; no sustituye esta prueba en los dos dispositivos.
- Segunda validación del instalador Windows: Core CI [50561912608](https://github.com/ClipForgeAIEditorPro/MultiLike-Studio/actions/runs/50561912608), commit `4562bd22a216f2cd2f238d01592109709713eaa3`: pasó sintaxis, integración del agente, pruebas de captura y compilación de WASAPI/WGC; el test verifica además el mensaje de firma incompatible y que no exista desinstalación automática. Se volvió a publicar el ZIP con el instalador actualizado (67,183 bytes; SHA-256 `72c3956add78b319077c6aec8a2b0a373969726afe8d6b6dbb79890e9118658d`).
