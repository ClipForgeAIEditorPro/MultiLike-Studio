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
- La escena compuesta se codifica y envía desde Android a **un destino RTMP/RTMPS por sesión**. El servicio conserva estado, permite detener desde la notificación y aplica reintentos de red acotados. Aún no hay fan-out a varios destinos ni Dual Canvas.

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
