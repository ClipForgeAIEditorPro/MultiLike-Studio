# Arquitectura — MultiLike Studio para TikTok mediante compartir pantalla

## Decisión funcional

MultiLike Studio será un **compositor móvil de escenas**. TikTok LIVE, no MultiLike, transmite el directo.

**PC (fuentes separadas) → USB/ADB reverse → Android (recepción + escena 9:16 + reproducción de audio) → TikTok comparte pantalla → público.**

No construir ni priorizar un publicador RTMP en MultiLike para este flujo. La ruta RTMP y el multistream del prototipo anterior quedan como código de laboratorio no requerido; no deben aparecer como paso obligatorio ni como objetivo de aceptación.

## Windows: capturador de señales

El agente local descubre y controla:
- Ventanas de Windows, incluidas las ventanas del navegador como una sola fuente. Enumerar ventanas no permite separar pestañas individuales de Chrome/Edge; la captura individual por pestaña requiere una integración adicional del navegador.
- Webcam por DirectShow/Media Foundation.
- Micrófono por DirectShow/WASAPI según el dispositivo.
- Audio del sistema mediante WASAPI loopback.

Cada fuente se activa y detiene de manera independiente. Juego, cámara y audio no deben mezclarse permanentemente en Windows.

Para vídeo se utiliza captura WGC/D3D11 y compresión H.264 de transporte con Intel Quick Sync cuando la prueba local confirme que el encoder funciona. El perfil de transporte debe poder configurarse por fuente. No usar x264 por CPU como ruta normal del equipo i5-8265U/UHD 620. La captura WGC requiere una ventana no minimizada. El hecho de que una ventana esté detrás de otra no siempre impide capturarla; algunos juegos reducen el renderizado si pierden foco.

La codificación de transporte es necesaria para mover vídeo por USB con latencia y ancho de banda razonables. No equivale a codificar el directo final: TikTok se encarga de la transmisión.

## Enlace USB local

- El canal de control del agente escucha solo en loopback.
- ADB reverse expone al Motorola los puertos locales necesarios del PC.
- RTSP intercalado sobre TCP transporta cada fuente de vídeo por el túnel USB; no depender de UDP.
- Las pistas de audio se transportan independientemente.
- No hay Wi-Fi, Cloudflare, nube ni puertos del router en el flujo inicial.

El estado de una fuente debe diferenciar: disponible, iniciando, capturando, publicando, recibida en Android, sin señal, detenida y error. No informar "activa" únicamente porque el proceso de captura siga vivo.

## Diagnóstico por etapas: requisito prioritario

El error observado por el usuario (se registran valores `captured_fps` pero Android indica que la fuente no entregó audio/vídeo) demuestra que no basta con mirar los FPS del capturador.

Cada diagnóstico debe comprobar y mostrar por separado:
1. **Captura:** WGC entrega fotogramas; registrar FPS y antigüedad del último frame.
2. **Codificador/publicador:** FFmpeg recibe esos frames, codifica y mantiene el publisher RTSP; registrar frames codificados, FPS, bitrate, errores y exit code.
3. **Servidor RTSP:** MediaMTX recibe el publisher en el path exacto y expone la pista correcta.
4. **Túnel USB:** ADB reverse sigue activo en el puerto RTSP; verificar el puerto remoto y la conexión desde el lado Android.
5. **Receptor Android:** ExoPlayer/Media3 completa DESCRIBE/SETUP/PLAY, reconoce las pistas y recibe paquetes/frames.
6. **Render Android:** el Surface/PlayerView está adjunto, recibe frames y los presenta en el lienzo.

El estado "captura 50 FPS" solo demuestra la etapa 1. No debe confundirse con señal recibida o vídeo visible.

## Android: editor y salida

### Editor de escenas
- Una composición de destino: vertical 9:16 (1080×1920 lógico; resolución de transporte independiente).
- Juego/navegador como capa principal; webcam como capa superpuesta opcional.
- Capas manipulables por pantalla táctil: mover, escalar, recortar, ordenar, ocultar, bloquear y ajustar opacidad.
- Pistas de micrófono y audio del sistema con controles independientes de volumen y medidores.
- Guardar/cargar escenas en el teléfono.
- La vista previa debe usar la misma composición que la salida siempre que sea viable, sin duplicar decodificadores innecesariamente.

### Salida TikTok
- Actividad o modo visual separado del editor.
- Renderiza únicamente el lienzo compuesto vertical, sin paneles, botones, menús ni marcas de diagnóstico.
- Pantalla inmersiva y encendida mientras el usuario la use.
- Conserva la conexión y la reproducción de fuentes mientras TikTok comparte pantalla.
- Audio recibido se reproduce como audio multimedia del dispositivo; la compatibilidad con la captura de audio de TikTok debe comprobarse en la cuenta y terminal reales.
- Salida limpia para compartir mediante TikTok LIVE → Mobile Gaming/Compartir pantalla. El flujo de compartir pantalla y los permisos los controla TikTok/Android, no MultiLike.

Android 14+ permite que el usuario comparta una aplicación o toda la pantalla mediante MediaProjection. La selección efectiva depende del flujo que TikTok presente en ese dispositivo. El usuario debe verificar que su cuenta dispone de la función de LIVE con compartir pantalla.

## Lo que no forma parte de este producto

- Emisión RTMP/RTMPS desde MultiLike.
- Claves de stream, panel de destinos y multistream.
- Dos composiciones 16:9/9:16 o encoders simultáneos.
- Servicio de publicación que se mantenga emitiendo aunque TikTok no esté capturando.
- Controles de OBS en Windows.
- Requisito de Wi-Fi o cloud.

## Estado de código previo

La rama contiene piezas del prototipo anterior:
- Agente Windows, catálogo de fuentes y publishers por fuente.
- WGC/FFmpeg/Quick Sync para vídeo.
- MediaMTX y túnel ADB reverse.
- Receptor de fuentes RTSP y editor Android.
- Código de prueba para componer y publicar RTMP desde Android.

El prototipo anterior añadía más trabajo de emisión de lo que el usuario necesita y no logró demostrar el recorrido básico de señal. No se debe declarar finalizado. Primero hay que arreglar y validar el recorrido PC → USB → Android. Después se implementa la salida visual 9:16 y la prueba con TikTok.

## Orden técnico de trabajo

1. Instrumentar y corregir el recorrido de una única fuente de vídeo desde el frame WGC hasta un frame pintado en Android.
2. Validar una fuente de audio del PC de extremo a extremo.
3. Validar cámara y micrófono como fuentes independientes.
4. Completar el lienzo de escenas vertical 9:16 y guardar/cargar layouts.
5. Crear el modo Salida TikTok a pantalla completa.
6. Comprobar con TikTok LIVE que la cuenta ofrece compartir pantalla, que la salida de MultiLike se captura y que el audio llega correctamente.
7. Realizar una prueba real de al menos 30 minutos y revisar A/V sync, FPS, memoria, CPU, temperatura y reconexión.

## Criterio de aceptación

El bloque PC → Android solo se considera terminado si hay vídeo visible sostenido y audio reproducible en el Motorola. Los FPS del proceso de captura, las pruebas unitarias y una compilación exitosa no sustituyen esa validación. El proyecto completo solo se acepta después de confirmar también la salida de pantalla con TikTok en el equipo del usuario.
