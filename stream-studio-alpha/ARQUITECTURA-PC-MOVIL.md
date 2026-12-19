# Flujo de producto: laptop como proveedor, celular como director

## Decisión funcional

El flujo principal de MultiLike Studio es:

**Laptop (juego + webcam + micrófono + audio del sistema) → enlace local → celular (escena + mezcla + codificación) → destino RTMP.**

La cámara del teléfono no es requisito ni fuente principal. La emisión directa desde cámara/pantalla Android que existe en el laboratorio se conserva como modo independiente opcional, útil cuando no se usa una laptop.

## Responsabilidades

### Agente Windows

- Descubre ventanas activas, cámaras DirectShow/Media Foundation, micrófonos y audio de salida WASAPI.
- Captura cada fuente de forma independiente. El juego no debe quedar pegado permanentemente a la webcam ni al micrófono.
- Expone catálogo y órdenes de inicio/parada por fuente mediante HTTP en 127.0.0.1:8766. El teléfono accede por ADB reverse USB. Publica cada fuente como un RTSP independiente en MediaMTX local, con un identificador por fuente.
- El capturador funciona separado de su interfaz: cerrar la ventana de ajustes no debe terminar una captura que está en uso.
- El endpoint de salud del agente informa la disponibilidad real del encoder H.264 Quick Sync tras una prueba breve, para no confundir que FFmpeg esté instalado con que la aceleración de vídeo funcione en ese equipo.
- La captura GDI de ventanas identifica el objetivo por su HWND obtenido del catálogo, no por el título visible, para evitar seleccionar otra ventana con el mismo nombre. Sigue siendo el método predeterminado y de respaldo.
- Windows Graphics Capture (WGC) ya se puede seleccionar como alternativa experimental. Haz doble clic en PREPARAR-WGC.cmd para descargar la última compilación aprobada e instalar el helper; si GitHub requiere iniciar sesión, abrirá la página para descargar el ZIP manualmente. Después ejecuta INICIAR-SERVIDOR-LOCAL.cmd wgc. El modo normal, sin argumento, mantiene GDI. WGC entrega fotogramas BGRA por una tubería a FFmpeg. Al iniciar WGC, el agente prueba el filtro Intel Quick Sync VPP con entrada BGRA, escala a la altura del perfil y salida de hardware QSV; si pasa, esa ruta GPU se activa para la ventana. Si no pasa o el controlador no la admite, se conserva el escalado compatible anterior. La textura WGC todavía se copia a memoria CPU y luego se carga a la GPU: no es zero-copy ni se declara más rápida hasta medirla en el i5/UHD 620. La capacidad se informa en el endpoint de salud y Android. Requiere Windows 10 1903 o posterior y una ventana no minimizada.
- Antes de aceptar capturas de vídeo, el agente ejecuta una prueba acotada de 30 fotogramas a 720p con el mismo encoder `h264_qsv` que usan los publishers. El resultado se muestra en Android como disponibilidad de Intel Quick Sync o un diagnóstico accionable. Esta comprobación informa de capacidad; no cambia automáticamente a codificación por CPU ni garantiza rendimiento sostenido.
- Usa codificación por hardware cuando esté disponible (Intel Quick Sync en este equipo), con degradación medida y seleccionable. No debe forzar una codificación software pesada como ruta normal.
- Cada publisher FFmpeg entrega métricas independientes mediante `-progress` cada dos segundos. El agente Windows expone FPS, bitrate, velocidad relativa (`speed`), fotogramas descartados/duplicados y antigüedad del último reporte para distinguir una captura activa de una que no alcanza tiempo real.
- El Motorola elige por cada fuente de vídeo uno de tres perfiles de transporte: Rendimiento (540p30 / 1.5 Mbps), Equilibrado (720p30 / 2.5 Mbps, predeterminado) o Calidad (1080p30 / 4.5 Mbps). Ajustan únicamente el RTSP enviado al teléfono; no cambian quién compone ni codifica la emisión RTMP final.
- No publica claves RTMP ni envía la emisión final a plataformas; la salida final la controla el celular.

### Aplicación Android

- En esta iteración consulta la laptop por USB ADB reverse; la detección y emparejamiento Wi-Fi autenticado todavía no están implementados.
- Presenta cada fuente como una entrada seleccionable e independiente: juego/ventana, cámara, micrófono y audio del sistema. La pantalla de fuentes inicia y detiene cada publisher por separado y muestra su estado/URL RTSP. Mientras esta pantalla está visible consulta automáticamente el estado cada dos segundos; evita sondeos solapados durante cambios de fuente y detiene el sondeo al pasar a segundo plano.
- Para juego y cámara permite escoger desde Android el perfil de transporte por fuente. El perfil se aplica al siguiente inicio; para cambiarlo hay que detener y volver a iniciar esa fuente. La pantalla de fuentes presenta las métricas FFmpeg por publisher; son indicadores de codificación/transporte, no una prueba de rendimiento gráfico final en el Motorola.
- El editor de escena muestra hasta dos vídeos RTSP (juego/ventana de fondo y webcam PiP), permite arrastrar, cambiar tamaño con pellizco y ordenar capas, y conserva el layout en el teléfono. El servicio de emisión abre esos streams para el compositor GL y los conecta a RootEncoder mediante superficies `SurfaceFilterRender`; no captura la interfaz de control. Mientras está visible, muestra un resumen de FPS, velocidad y bitrate de las fuentes de vídeo de la laptop, sondeado cada dos segundos sin reconstruir los reproductores.
- Tanto la previsualización como el servicio de emisión fuerzan RTP intercalado sobre TCP para las señales RTSP. Esto evita depender del reenvío UDP en el túnel ADB reverse USB; no reduce el número de decodificadores ni el bitrate de las fuentes.
- Las pistas RTSP de micrófono y audio del sistema se decodifican con Media3 a PCM estéreo de 48 kHz y entran a `PcmMixAudioSource`, que mezcla con ganancias independientes. El editor expone controles separados por pista.
- La escena compuesta se codifica una vez desde Android y, en la ruta de un destino, se publica mediante `RtmpStream`. La ruta opt-in de varios destinos usa `MultiStream` de RootEncoder 2.8.2 para distribuir el mismo programa codificado a entre dos y cuatro endpoints RTMP/RTMPS del mismo grupo de salida. Cada destino tiene estado y reintentos acotados independientes. Todos comparten resolución, FPS, bitrate y Canvas; esta integración ya está conectada al servicio y a la interfaz, pero sigue siendo experimental hasta completar pruebas físicas en el Motorola. Dual Canvas (16:9 + 9:16) todavía no está implementado.

## Estado del gestor de destinos

Se añadió una capa independiente del encoder en Android: modelo de destino, estados normalizados, validación RTMP/RTMPS, rechazo de IDs/endpoints duplicados y agrupación por salida compatible. El límite es de cuatro destinos por sesión. La ruta de un destino conserva `RtmpStream`; la ruta de dos a cuatro destinos del mismo grupo usa el adaptador aislado `RootEncoderMultiDestinationAdapter` sobre `MultiStream` 2.8.2. La interfaz acepta hasta tres destinos adicionales y oculta sus claves. Las pruebas unitarias y la compilación del APK pasan en CI para el commit `3f1ed9d`. La integración está conectada, pero no se considera validada para producción hasta probar conexiones, fallos/reintentos y parada independiente en un dispositivo físico.

## Evaluación de motores Android y decisión de arquitectura (diciembre de 2026)

Se compararon RootEncoder 2.8.2, StreamPack 3.2.1 y HaishinKit Android 0.20.3 contra los requisitos reales del proyecto: recibir fuentes RTSP de la laptop, componer en OpenGL, mezclar audio, publicar RTMP/RTMPS, compartir una codificación entre destinos equivalentes y crear dos composiciones independientes cuando se necesite horizontal + vertical.

### Decisión

**Mantener RootEncoder como motor de publicación de la primera versión funcional; no migrar el servicio completo todavía.** RootEncoder tiene una comunidad y trayectoria considerablemente mayores, ya está integrado en el compositor actual y ofrece MultiStream para distribuir el mismo flujo codificado a varios clientes. Es la opción de menor riesgo para resolver primero el multistream del mismo Canvas sin duplicar encoders. No significa que sea el mejor motor para todas las funciones futuras ni que MultiStream ya esté integrado.

**Adoptar StreamPack como candidato prioritario para un prototipo aislado de Dual Canvas y pipelines personalizados**, no como reemplazo inmediato. StreamPack 3.2.1 aporta fuentes personalizadas por Surface, procesadores de vídeo reemplazables, pipelines con varias salidas y separación explícita entre salida compartida y encoders independientes. Su DualStreamer produce dos salidas con encoders independientes; su DualEndpoint comparte la codificación para dos endpoints; StreamerPipeline permite construir pipelines con más salidas, advirtiendo que cada encoder adicional consume recursos. Es una arquitectura prometedora para estudiar el Dual Canvas, pero la integración actual usa SceneSurfaceLayer y el compositor GL de RootEncoder: antes de migrar hay que demostrar que las fuentes RTSP, el mezclador PCM, la previsualización y el control de capas se pueden portar sin duplicar decodificadores ni aumentar la latencia.

**No adoptar HaishinKit todavía.** Su API reúne captura, composición y publicación, y anuncia varios destinos, pero SRT, WHIP/WHEP y Vulkan figuran como experimentales en la documentación consultada. No aporta una ventaja probada que justifique sustituir el pipeline ya construido en esta etapa.

### Compatibilidad y coste de migración

El módulo Android del proyecto usa actualmente Android Gradle Plugin 8.7.3, Kotlin 2.2.21, compileSdk 35 y minSdk 26. StreamPack 3.2.1 anuncia actualización a AGP 9+ y sus artefactos publicados declaran Kotlin 2.4.10. Adoptarlo ahora arrastraría una actualización importante del toolchain y de dependencias, además de reescribir la entrada de vídeo personalizada y el compositor. No se debe hacer esa migración en la rama funcional sin una rama de prueba, compilación reproducible y comparación en el Motorola.

### Ruta técnica aprobada

1. Mantener `RtmpStream` como ruta estable de un destino y `MultiStream` como ruta opt-in experimental de varios destinos con el mismo Canvas.
2. Completar pruebas físicas del fan-out: dos destinos reales de prueba, fallo de una plataforma sin detener la otra, reintentos, parada/reinicio, sincronía de audio y estabilidad térmica en el Motorola Edge 50 Fusion.
3. Añadir un prototipo StreamPack aislado, sin reemplazar la aplicación funcional, para medir una segunda composición 9:16 junto a la 16:9 y comparar CPU, memoria, número de instancias MediaCodec, FPS, latencia y temperatura.
4. Elegir el motor del Dual Canvas solo con resultados de compilación y pruebas físicas. Si StreamPack no reduce errores/coste o no se integra limpiamente, conservar RootEncoder y separar dos pipelines GL/encoder bajo control propio.
5. No actualizar AGP/Kotlin ni sustituir dependencias en bloque hasta que el prototipo demuestre beneficio y el CI Android esté preparado.

Referencias: RootEncoder y su soporte de protocolos/codificación: https://github.com/pedroSG94/RootEncoder ; StreamPack 3.2.1 y su changelog: https://github.com/ThibaultBee/StreamPack/releases ; documentación de StreamPack sobre pipelines, DualStreamer y DualEndpoint: https://thibaultbee.github.io/StreamPack/advanced/Streamers/ y https://thibaultbee.github.io/StreamPack/use_cases/LiveAndRecordSimultaneously/ ; HaishinKit Android: https://docs.haishinkit.com/kt/latest/index.html .

## Separación de transporte y control

El canal de control no se mezcla con el audio/video. El protocolo debe incluir:

- Emparejar: asociar explícitamente el teléfono y la laptop con un código temporal de seis dígitos.
- Obtener fuentes: devolver el catálogo versionado de fuentes y su disponibilidad.
- Iniciar/detener fuente: arrancar o liberar una fuente concreta por su ID, sin modificar las demás.
- Estado de fuente: informar cambios como cámara desconectada, ventana cerrada, micrófono ocupado o captura detenida.
- Señal de vida: detectar pérdida de enlace y marcar fuentes sin señal sin borrar la escena del teléfono.
- Revisiones de escena y confirmaciones: aceptar cambios con revisión monotónica para evitar que dos dispositivos sobrescriban silenciosamente la configuración.

El transporte actual usa un publisher RTSP por fuente hacia MediaMTX enlazado a loopback; ADB reverse transporta el tráfico al teléfono. No hay acceso Wi-Fi ni emparejamiento propio todavía. Antes de exponer un agente a LAN se deberá implementar pairing, autenticación mutua y cifrado. No abrir puertos del router ni depender de nube.

## Contrato inicial del catálogo de fuentes

El script windows/FUENTES.ps1 devuelve JSON schemaVersion 2 con:

- id: identificador de fuente estable para el dispositivo mientras conserve su identidad.
- kind: window, camera, microphone o system_audio.
- mediaType: video o audio.
- displayName: nombre legible para la lista de fuentes del teléfono.
- backend: mecanismo de captura, sin acoplar la interfaz a FFmpeg.
- availability: estado de descubrimiento; el estado de captura se notificará por separado.
- diagnostics: resumen de qué enumeradores/herramientas estaban disponibles.

Las ventanas usan identidad de sesión (proceso + handle), por lo que el ID puede cambiar al cerrar y volver a abrir el juego. Las cámaras y los dispositivos de audio se identifican por backend y nombre detectado. La aplicación no debe guardar los handles de Windows como identidad persistente.

## Estado real frente al objetivo

Implementado ahora: catálogo versionado de ventanas/cámaras/micrófonos/audio WASAPI; agente Windows loopback-only con control por USB ADB; captura independiente y publisher RTSP por fuente; selección e inicio/parada desde Android; tres perfiles de transporte de vídeo elegibles en el Motorola (540p30/1.5 Mbps, 720p30/2.5 Mbps y 1080p30/4.5 Mbps); lienzo 16:9 con hasta dos capas de vídeo movibles/redimensionables; superficies GL conectadas al encoder RootEncoder; decodificación y mezcla PCM estéreo de micrófono/audio del sistema con volumen separado; salida RTMP/RTMPS desde el celular a un destino; perfiles H.264 adaptativos, reintentos acotados y notificación de parada. El APK 0.12.0-lab superó pruebas unitarias y compilación Android CI.

Pendiente: validar físicamente en el Motorola el descubrimiento por USB, streams de vídeo/audio reales, sincronía A/V, emisión RTMP privada, reconexión, estabilidad prolongada, temperatura y consumo. La vista previa del editor y el servicio de emisión pueden abrir decodificadores separados para los mismos RTSP, por lo que se debe medir y optimizar el coste de decodificación. La ruta de juego usa GDI provisional; debe migrar a Windows Graphics Capture/D3D11 después de medir. También faltan selección avanzada/recorte/bloqueo/deshacer, overlays, Dual Canvas, varios destinos RTMP simultáneos, pairing Wi-Fi autenticado y gestión protegida de credenciales con Android Keystore.

## Orden de implementación

1. Validar físicamente en el Motorola el catálogo, arranque/parada de fuentes y vídeo RTSP por USB.
2. Probar una escena real (juego + webcam) y audio real (micrófono + WASAPI) con un destino RTMP privado; medir sincronía, FPS, latencia, temperatura y estabilidad de 20–30 minutos.
3. Reducir la decodificación duplicada entre vista previa y emisión; perfilar memoria, CPU/GPU y uso de MediaCodec en el Motorola.
4. Mejorar selección de fuentes, orden, recorte, bloqueo, visibilidad, deshacer/rehacer y overlays sin perder el layout.
5. Reemplazar GDI por Windows Graphics Capture/D3D11 y medir CPU/GPU/QSV.
6. Añadir destinos RTMP múltiples compartiendo una codificación cuando los perfiles sean compatibles, o encoders independientes cuando sea necesario.
7. Implementar Dual Canvas con composiciones horizontal/vertical independientes y fuentes compartidas.
8. Añadir pairing Wi-Fi autenticado y proteger credenciales con Android Keystore antes de habilitar redes locales abiertas.

No declarar un bloque terminado solo porque compile: cada bloque requiere pruebas de integración y medición en hardware real.


## Decisión técnica: multistream y Dual Canvas

La dependencia actual es RootEncoder 2.8.2. Su clase `com.pedro.library.multiple.MultiStream` permite conectar varios clientes RTMP/RTSP/SRT/UDP a una misma instancia de `StreamBase`. El código inicia el encoder compartido una vez y cada cliente RTMP recibe la resolución y FPS de ese encoder. Por tanto:

- **Multistream de un mismo Canvas:** reutilizar una única composición GL y una única codificación H.264/AAC para enviar el mismo programa a varios destinos compatibles. Cada destino conserva su propia conexión, autenticación, reconexión y estado. Esta es la ruta preferida para varios destinos horizontales con el mismo formato.
- **No confundir multistream con Dual Canvas:** `MultiStream` no produce una composición 16:9 y otra 9:16 independiente; sus clientes comparten el mismo encoder y la misma resolución. No se debe prometer que una salida vertical y otra horizontal tendrán encuadres diferentes usando solamente varios clientes RTMP.
- **Dual Canvas real:** requiere dos composiciones lógicas independientes (layout, recorte, posición, overlays y resolución por salida). La implementación debe compartir las fuentes RTSP decodificadas cuando sea técnicamente seguro, pero separar el render final y los encoders por formato. Debe medirse la carga térmica y de MediaCodec del Motorola antes de habilitar ambas salidas simultáneamente.
- **No duplicar por plataforma sin necesidad:** destinos con el mismo formato deben agruparse en una salida codificada compartida; solo los formatos/encuadres incompatibles justifican una segunda salida codificada.
- **Límite de seguridad:** no reemplazar `RtmpStream` por `MultiStream` a ciegas. Primero crear una capa de gestión de destinos, adaptar los callbacks por destino, probar inicio/parada/reintento aislado y confirmar que una falla de un destino no detiene los demás.

Referencia técnica consultada: RootEncoder `MultiStream.kt` (clase experimental, Apache-2.0), que documenta múltiples clientes y muestra que la resolución/FPS se heredan del encoder común: https://github.com/pedroSG94/RootEncoder/blob/master/library/src/main/java/com/pedro/library/multiple/MultiStream.kt . El mantenedor también recomienda esta clase para emitir simultáneamente a varios destinos: https://github.com/pedroSG94/RootEncoder/issues/1853 .

### Orden actualizado de implementación de salidas

1. Mantener estable el destino RTMP único actual y validar físicamente una sesión completa en el Motorola.
2. Introducir un gestor de destinos independiente del compositor, con estados por destino y pruebas unitarias.
3. Añadir multistream para destinos que compartan la misma composición/resolución, sin multiplicar el encoder.
4. Añadir Dual Canvas como dos programas de salida independientes, reutilizando decodificadores cuando sea seguro y usando encoders separados por formato.
5. Incorporar límites adaptativos de FPS/bitrate y protección térmica; si el teléfono no sostiene ambas salidas, informar y ofrecer degradación controlada en lugar de congelar el directo.

## Adaptador RTMP mult destino aislado (validación pendiente)

Se añadió `RootEncoderMultiDestinationAdapter.kt` sobre la API real de RootEncoder 2.8.2.
Este adaptador crea un único `MultiStream` para destinos RTMP compatibles con una misma
composición y codificación. Cada destino recibe su propio `ConnectChecker`, estado, contador
de reintentos y bitrate informado a la capa de presentación. Las claves RTMP no se envían a
la interfaz ni se escriben en logs.

El adaptador permanece **aislado y no está conectado a `RtmpCameraStreamService`**. La ruta
estable de un solo destino no cambia. Antes de integrarlo faltan compilación CI, pruebas del
ciclo de vida y pruebas físicas en el Motorola.

### Precaución confirmada en RootEncoder 2.8.2

En `MultiStream.stopStream(type, index)`, la biblioteca calcula si debe parar el encoder
compartido antes de desconectar el cliente seleccionado. Cuando ese cliente es el último activo,
la comprobación todavía lo ve transmitiendo y no detiene el encoder. El adaptador compensa ese
orden desconectando primero el destino y llamando después al `stopStream()` compartido solo
cuando su conjunto de destinos activos queda vacío. Esta compensación debe probarse con:
parada del último destino, parada de uno entre varios, desconexión inesperada y liberación total.

Los reintentos se limitan por destino usando `RtmpRetryPolicy`; un error terminal de un
destino no debe detener los demás. Si se requiere un Canvas con otra resolución o relación de
aspecto, no se debe añadir a este mismo grupo: necesitará otro pipeline/compositor/encoder.
