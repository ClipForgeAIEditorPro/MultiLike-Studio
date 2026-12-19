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
- Servicio de emisión de escena en primer plano con Dual Canvas integrado en código: cada formato usa su propio `StreamBase`, compositor GL, superficies RTSP/Media3 y encoder RootEncoder. La mezcla PCM de micrófono/audio del sistema se consume una vez y se reparte a handles `AudioSource` independientes con timestamp común. Si no se pueden preparar ambos perfiles al mismo escalón, se liberan los recursos parciales y se prueba el siguiente perfil inferior.
- Enrutamiento por destino: el destino principal elige horizontal 16:9 o vertical 9:16; cada destino adicional hereda ese formato o especifica `|horizontal` / `|vertical`. Los destinos del mismo perfil comparten un programa codificado; los perfiles distintos usan pipelines separados. El monitor respeta el perfil del primer destino.
- Editor vertical independiente antes del directo: esquema visual 9:16, selector de capa, posición, tamaño, opacidad, giro, visibilidad, bloqueo y recorte/zoom/pan; guarda la composición vertical en la escena sin sobrescribir la horizontal. La composición vertical se ajusta antes de emitir; los manejadores horizontales en directo no se reutilizan para fingir edición vertical.
- Límite de rendimiento pendiente: las fuentes RTSP se decodifican separadamente en cada pipeline porque RootEncoder 2.8.2 no expone una ruta EGL compartida segura. Con dos fuentes y dos perfiles pueden existir hasta cuatro decodificadores Media3 y dos encoders. Hay fallback coordinado de resolución/bitrate, pero falta medir memoria, FPS y temperatura en el Edge 50 Fusion.
- Siguen pendientes overlays avanzados, selección de pestaña de navegador, protección completa de credenciales con Android Keystore y aceptación física prolongada. CI verifica pruebas unitarias y compilación; no demuestra que el teléfono sostenga ambos formatos durante 30–60 minutos.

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
- [Implementado + CI] Contratos horizontal 1280×720 y vertical 720×1280; destinos agrupados por formato con un encoder group por lienzo.
- [Implementado + CI] Dos pipelines independientes: cada formato posee su `StreamBase`, compositor GL, filtros/superficies y encoder RootEncoder.
- [Implementado + CI] Mezcla PCM compartida con fan-out a handles `AudioSource` independientes; el bloque PCM y el timestamp se distribuyen a ambos outputs.
- [Implementado + CI] Composiciones persistentes independientes por preset; migración de esquema v1 a v2 y remapeo conservador de IDs de fuentes.
- [Implementado + CI] Selector de formato del destino principal y formato opcional por destino adicional. Destinos del mismo perfil comparten un programa; perfiles distintos se codifican por separado.
- [Implementado + CI] Editor vertical independiente antes del directo, con vista esquemática, selección de capa, geometría, opacidad, visibilidad, giro, bloqueo y crop; se conserva intacto el lienzo horizontal.
- [Implementado + CI] Preview/monitor ajustado al perfil del primer destino; los controles horizontales no se aplican a una emisión vertical.
- [Límite conocido] Los decodificadores RTSP no se comparten todavía entre perfiles: con dos fuentes y dos formatos se pueden abrir hasta cuatro decodificadores Media3 más dos encoders. Fallback conjunto de calidad baja escalones de salida si ambos perfiles no se preparan en el mismo nivel.
- [Implementado + CI] Panel de diagnóstico en vivo: FPS objetivo y FPS de salida RootEncoder, bitrate reportado, decodificadores/fuente, resolución, frames descartados, init/primer frame/offset, codec errors, PSS de la app, CPU del proceso, RAM libre y estado térmico; refresco cada 3 s, caducidad del FPS tras 5 s y filtrado de claves/URLs.
- [Implementado + CI] Recomendaciones en vivo según térmica, memoria, FPS de salida, cuadros descartados por ventana de 3 s y CPU de la app. Son alertas/recomendaciones; no cambian el perfil ni reinician una emisión automáticamente.
- [Implementado + CI] Historial privado exportable de hasta 60 minutos (1.200 muestras a intervalos de 3 s); se conserva después de detener el directo y se comparte como archivo de texto mediante FileProvider seguro. Cada sesión empieza con un registro nuevo.
- [Implementado + CI] Escritura de muestras en executor serial de baja prioridad, fuera del hilo principal; el registro permanece en archivo temporal privado y solo se publica después de completar la cola al detenerse. El archivo compartible nunca expone una sesión parcial.
- [Pendiente de aceptación física] Medir memoria, número real de instancias MediaCodec, FPS de salida, latencia A/V y temperatura durante 30–60 minutos en el Edge 50 Fusion. Ajustar los umbrales/perfiles según los datos reales del teléfono.

Aceptación: CI verde más prueba física prolongada en el Edge 50 Fusion; CI por sí sola no es aceptación de hardware.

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
