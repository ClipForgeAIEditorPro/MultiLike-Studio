# Plan de implementación de producción — MultiLike Studio

Fecha de revisión: 2026-12-19
Rama de trabajo: `studio/core-engine`
Regla: `main` permanece intacta. No publicar APKs intermedias como entregas funcionales.

## 1. Arquitectura no negociable

- Windows es proveedor de señales. Ejecuta el juego y captura únicamente fuentes activadas.
- Android (Motorola Edge 50 Fusion) dirige escenas, mezcla audio, compone, codifica la salida final y transmite.
- El enlace inicial es USB con ADB reverse y servicios enlazados a loopback.
- La compresión H.264 de transporte en Windows no es la codificación final del directo. Se debe medir su impacto; no prometer carga cero.
- Webcam, micrófono, audio del sistema y juego permanecen como fuentes independientes.
- No almacenar claves RTMP en repositorio, registros ni preferencias sin cifrado.

## 2. Estado verificado en el código de la rama

### Windows
- Agente HTTP local con catálogo de ventanas, cámaras, micrófonos y audio del sistema.
- Workers independientes y rutas RTSP por fuente.
- WGC está configurado como backend predeterminado en `INICIAR-SERVIDOR-LOCAL.cmd` y `server-only.ps1`.
- El helper WGC usa `GraphicsCaptureItem::CreateForWindow(HWND)`, D3D11 y entrega BGRA a FFmpeg.
- El helper rechaza explícitamente ventanas minimizadas.
- La ruta WGC copia la textura D3D11 a memoria CPU mediante staging + Map; no es zero-copy.
- La salida de captura requiere un HWND de ventana. No enumera pestañas individuales de Chrome/Edge.
- El worker espera a que FFmpeg produzca medios antes de declarar iniciada una fuente.
- El backend GDI continúa disponible como legado dentro de módulos, aunque el lanzador normal ya no lo selecciona.

### Android
- Pantalla principal con accesos a Fuentes de laptop, Editor de escenas y modo autónomo.
- Catálogo y control de publishers Windows por USB.
- Editor actual: hasta dos capas RTSP; selección, arrastre, escala, rotación, recorte/encuadre, orden, bloqueo, visibilidad y opacidad por capa; controles accesibles mediante desplazamiento vertical y previsualización separada del monitor de salida. El historial de transformaciones permite deshacer/rehacer hasta 40 cambios. La disposición más reciente se conserva automáticamente por ID de fuente.
- Biblioteca local de escenas: permite guardar hasta 12 presets con nombre, cargar, actualizar y eliminar. Guarda las propiedades de cada capa (incluido giro y recorte) y los niveles de micrófono/audio del sistema. Para fuentes Windows cuyo ID cambie, la carga intenta vincular por tipo solo cuando existe una única coincidencia; no inicia capturas detenidas ni adivina entre varias ventanas/cámaras.
- Servicio de emisión de escena en primer plano, compositor basado en superficies RootEncoder, mezcla de audio PCM y salida horizontal. El contrato `SceneCanvasProfile` ya tipa 1280×720 y 720×1280; el enrutador agrupa destinos por formato y el servicio actual rechaza formatos mixtos/verticales hasta integrar dos compositores y encoders independientes.
- Multidestino RTMP/RTMPS conectado mediante RootEncoder MultiStream para el mismo grupo de salida; continúa experimental hasta pruebas reales. El componente `PcmMixAudioBus` ya ofrece una línea PCM compartida a handles `AudioSource` independientes con timestamps comunes; todavía no está conectado a dos encoders en el servicio.
- Siguen pendientes Dual Canvas 16:9 + 9:16, overlays avanzados, selección de pestaña de navegador y protección completa de credenciales con Android Keystore. El historial de deshacer/rehacer y la biblioteca local de escenas ya existen a nivel de código y pruebas automatizadas; su interacción y comportamiento en emisión aún requieren aceptación física en el Motorola.

## 3. Límites de captura que deben resolverse correctamente

1. WGC puede capturar una ventana no maximizada y cubierta por otras ventanas, pero no una ventana minimizada.
2. Capturar una ventana de Chrome/Edge no equivale a capturar una pestaña concreta. Si una pestaña está en segundo plano, el HWND del navegador no proporciona una fuente independiente para esa pestaña.
3. Algunos juegos reducen o detienen su renderizado cuando pierden el foco. Ningún capturador puede inventar fotogramas nuevos si el juego deja de renderizar.
4. Para pestañas individuales, diseñar un conector de navegador (extensión Chrome/Edge con permisos explícitos y protocolo local autenticado). No usar depuración remota abierta ni puertos inseguros.
5. Para juegos que no funcionen con WGC, evaluar captura por API/grabación de juego soportada por Windows y un backend alternativo; medir antes de elegirlo. No inyectar código ni intervenir en el proceso del juego.
6. Medir FPS reales capturados, FPS enviados, fotogramas repetidos, CPU/GPU, latencia y coste del encoder QSV en el i5-8265U/UHD 620.

## 4. Bloques de implementación y puertas de aceptación

### Bloque A — captura Windows robusta
- Separar enumeración, selección, backend y publisher mediante contratos tipados/versionados.
- Probar WGC con ventana cubierta, ventana redimensionada, juego sin foco, juego minimizado, cierre de ventana y cambio de resolución.
- Añadir detección de frames congelados y estados diferenciados: sin HWND, minimizada, sin frames, encoder fallido, activa.
- Medir carga y confirmar QSV con prueba real del publisher, no solo con una prueba sintética.
- Mantener workers independientes: una fuente que falla no debe detener las demás.

Aceptación: pruebas automatizadas del agente y helper; prueba física reproducible con juego real; métricas de captura/transporte registradas sin datos sensibles.

### Bloque B — estudio Android real
- Sustituir el lienzo fijo de laboratorio por un editor adaptable con lienzo horizontal/vertical.
- Modelo de escena serializable con IDs estables, capas, transformaciones, recorte, visibilidad y bloqueo.
- Controles táctiles para mover/escalar/rotar/recortar, selección clara, guías y orden de capas.
- Deshacer/rehacer, guardar/cargar escenas y recuperación ante cierre.
- Decodificación compartida entre preview y compositor cuando sea viable; no duplicar decoders sin medición.
- La UI debe reflejar estados del servicio, no estados optimistas.

Aceptación: pruebas unitarias de modelo/layout/persistencia y prueba de interacción en Motorola; ningún control decorativo o sin acción.

### Bloque C — audio y salida
- Mezclador por pista con ganancia, mute, medidores y sincronía.
- Audio de juego/sistema y micrófono separados hasta el mezclador del teléfono.
- Persistencia segura de destinos mediante Android Keystore.
- Reconexión aislada por destino, sin detener otros destinos.
- Perfiles de salida y diagnóstico de MediaCodec/temperatura.

Aceptación: prueba privada de emisión con sincronía A/V y fallos inducidos; no publicar claves ni registros sensibles.

### Bloque D — Dual Canvas y multistream
- [Base de contrato] Perfiles tipados 1280×720 y 720×1280; destinos agrupados por formato y rechazo seguro mientras el servicio solo disponga de un compositor.
- [Base de audio] Fan-out PCM a varios `GetMicrophoneData` independientes, con bloque PCM y timestamp compartidos; se conserva el mezclador actual de una salida.
- [Base de composición] Cada preset guarda una composición horizontal y otra vertical independientes, con geometría, orden, bloqueo, visibilidad, opacidad, rotación, proporción de fuente y crop; esquema v1 migra a v2. Los IDs de fuentes se reatan por ID exacto o tipo único, sin elegir arbitrariamente fuentes duplicadas.
- Dos composiciones independientes: 1280x720 y 720x1280.
- Fuentes decodificadas compartidas cuando sea posible, transformaciones por lienzo y encoder independiente por formato.
- Destinos agrupados por formato/perfil compatible; no forzar resolución o bitrate únicos cuando los destinos difieran.
- Medir memoria, instancias MediaCodec, FPS, latencia y temperatura durante 30–60 minutos.

Aceptación: prueba física prolongada en el Edge 50 Fusion; reducir resolución/FPS si el hardware no sostiene el objetivo.

### Bloque E — integración y entrega
- Empaquetado Windows reproducible con versiones y hashes.
- APK release firmada y versionada; no usar debug APK como producto.
- Instalación limpia/actualización, permisos, reinicio, reconexión USB y recuperación ante errores.
- Checklist funcional por cada ruta de usuario.

Aceptación: todos los bloques anteriores aprobados. CI verde por sí solo no constituye aceptación final.

## 5. Reglas de trabajo

- Trabajar en bloques verticales completos: contrato, implementación, pruebas, integración y documentación.
- Antes de cada cambio revisar el código real y los contratos existentes.
- No actualizar AGP/Kotlin ni cambiar el motor completo sin prototipo aislado y evidencia.
- No crear releases ni artefactos APK de prueba para el usuario mientras el bloque no cumpla su puerta de aceptación.
- Registrar con precisión qué pasó en CI y qué falta validar en hardware.
- No marcar funciones como terminadas por existir una pantalla, botón o clase.
