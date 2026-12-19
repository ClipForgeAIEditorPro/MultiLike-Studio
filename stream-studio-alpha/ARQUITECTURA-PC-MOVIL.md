# Flujo de producto: laptop como proveedor, celular como director

## Decisión funcional

El flujo principal de MultiLike Studio es:

**Laptop (juego + webcam + micrófono + audio del sistema) → enlace local → celular (escena + mezcla + codificación) → destino RTMP.**

La cámara del teléfono no es requisito ni fuente principal. La emisión directa desde cámara/pantalla Android que existe en el laboratorio se conserva como modo independiente opcional, útil cuando no se usa una laptop.

## Responsabilidades

### Agente Windows

- Descubre ventanas activas, cámaras DirectShow/Media Foundation, micrófonos y audio de salida WASAPI.
- Captura cada fuente de forma independiente. El juego no debe quedar pegado permanentemente a la webcam ni al micrófono.
- Publica los medios de cada fuente al celular y recibe órdenes para iniciar, pausar, cambiar o liberar una fuente.
- El capturador funciona separado de su interfaz: cerrar la ventana de ajustes no debe terminar una captura que está en uso.
- Usa codificación por hardware cuando esté disponible (Intel Quick Sync en este equipo), con degradación medida y seleccionable. No debe forzar una codificación software pesada como ruta normal.
- No publica claves RTMP ni envía la emisión final a plataformas; la salida final la controla el celular.

### Aplicación Android

- Descubre y empareja la laptop en una red local privada o por conexión USB compatible.
- Presenta cada fuente como una entrada seleccionable e independiente: juego/ventana, cámara, micrófono y audio del sistema.
- Decodifica las fuentes seleccionadas y compone la escena en el celular mediante superficies y EGL/OpenGL ES.
- Permite ordenar capas, mover, escalar, recortar, ajustar visibilidad y volumen de cada fuente, y preparar cambios antes de aplicarlos al directo.
- Mezcla audio por fuente, mantiene sincronía A/V y codifica una salida final. Inicialmente una salida RTMP real; multistream y Dual Canvas vendrán después de validar el motor base.

## Separación de transporte y control

El canal de control no se mezcla con el audio/video. El protocolo debe incluir:

- Emparejar: asociar explícitamente el teléfono y la laptop con un código temporal de seis dígitos.
- Obtener fuentes: devolver el catálogo versionado de fuentes y su disponibilidad.
- Iniciar/detener fuente: arrancar o liberar una fuente concreta por su ID, sin modificar las demás.
- Estado de fuente: informar cambios como cámara desconectada, ventana cerrada, micrófono ocupado o captura detenida.
- Señal de vida: detectar pérdida de enlace y marcar fuentes sin señal sin borrar la escena del teléfono.
- Revisiones de escena y confirmaciones: aceptar cambios con revisión monotónica para evitar que dos dispositivos sobrescriban silenciosamente la configuración.

El transporte de medios tendrá un flujo independiente por fuente, buffers acotados y reconexión aislada. No se abrirán puertos del router ni se dependerá de un servidor en la nube. La exposición de red debe estar desactivada hasta completar emparejamiento y controles de acceso.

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

Implementado ahora: inventario local de ventanas, cámaras y micrófonos mediante FFmpeg/DirectShow, audio del sistema cuando el helper WASAPI está presente, IDs deterministas para dispositivos y pruebas unitarias del parser.

Todavía no implementado: servicio de emparejamiento remoto, selección de fuente desde el teléfono, captura independiente de todas las fuentes, transporte simultáneo de varias fuentes, compositor Android de escenas y mezcla individual por fuente. La vista RTSP única actual es una prueba de transporte, no el mezclador final.

## Orden de implementación

1. Catálogo de fuentes fiable y testeado en Windows.
2. Agente Windows en segundo plano con emparejamiento local autenticado y comandos de captura.
3. Publicación independiente de ventana/juego, webcam, micrófono y audio del sistema.
4. Receptor Android multi-fuente con previsualizaciones y estados de señal.
5. Compositor de escena en Android: capas, transformaciones, recorte y mezcla de audio.
6. Codificador final en Android, destinos RTMP y pruebas físicas de estabilidad.
7. Dual Canvas y multistream una vez que una emisión móvil completa esté validada.

No declarar un bloque terminado solo porque compile: cada bloque requiere pruebas de integración y medición en hardware real.
