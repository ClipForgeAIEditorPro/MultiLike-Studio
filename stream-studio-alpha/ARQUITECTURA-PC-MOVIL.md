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
- Usa codificación por hardware cuando esté disponible (Intel Quick Sync en este equipo), con degradación medida y seleccionable. No debe forzar una codificación software pesada como ruta normal.
- No publica claves RTMP ni envía la emisión final a plataformas; la salida final la controla el celular.

### Aplicación Android

- En esta iteración consulta la laptop por USB ADB reverse; la detección y emparejamiento Wi-Fi autenticado todavía no están implementados.
- Presenta cada fuente como una entrada seleccionable e independiente: juego/ventana, cámara, micrófono y audio del sistema.
- La pantalla de fuentes inicia y detiene cada publisher por separado y muestra su estado/URL RTSP. SceneEditorActivity decodifica hasta dos streams de vídeo simultáneos con Media3 RTSP sobre TCP; muestra juego/ventana como fondo y webcam como PiP, permite arrastrar, cambiar tamaño con pellizco y traer al frente, y guarda el layout local en el teléfono. El audio se lista aparte sin mezclarse.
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

Implementado ahora: catálogo versionado de ventanas/cámaras/micrófonos/audio WASAPI; agente de control limitado a 127.0.0.1 y USB ADB; endpoints para estado e inicio/parada; workers de captura separados; publishers RTSP independientes y pruebas de CI para el parser, API y construcción de comandos. Android presenta el catálogo y controla cada worker de forma individual.

Pendiente: validar físicamente cámaras/audio en laptop y preview RTSP en Motorola; conectar el compositor de capas al input de encoder RootEncoder; añadir mezcla independiente de micrófono y audio de sistema; salida RTMP de la escena compuesta; persistencia/edición avanzada (recorte, bloqueo, deshacer/rehacer). La vista previa usa Media3 PlayerView y no es aún el compositor que alimenta el encoder. La ruta de juego usa GDI provisional y debe migrar a Windows Graphics Capture/D3D11 después de medir.

## Orden de implementación

1. Validar físicamente los publishers independientes y la conexión RTSP por USB en el Motorola.
2. Validar la previsualización RTSP por USB y medir decodificación, FPS, latencia y temperatura del Motorola.
3. Crear un compositor de vídeo de varias superficies y conectarlo al encoder RootEncoder sin capturar la interfaz de controles.
4. Mezclar micrófono + audio del sistema de la laptop con control de volumen individual y sincronía A/V.
5. Transmitir esa escena compuesta por RTMP desde el celular y validar reconexión/temperatura.
6. Añadir recorte, bloqueo, orden persistente y edición sin pérdida de layout.
7. Reemplazar GDI por Windows Graphics Capture/D3D11 y medir CPU/GPU/QSV.
8. Dual Canvas y multistream una vez validada una emisión móvil completa.

No declarar un bloque terminado solo porque compile: cada bloque requiere pruebas de integración y medición en hardware real.
