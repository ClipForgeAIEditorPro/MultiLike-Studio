# Contrato del producto — MultiLike Studio

## Objetivo principal

MultiLike Studio es un estudio de streaming móvil. **El Motorola es el centro de control y el motor que produce y transmite el directo.** La laptop es un proveedor de señales: ejecuta el juego y entrega al teléfono las fuentes que el usuario elija.

Flujo obligatorio del producto:

**Laptop (fuentes seleccionadas) → enlace local → Motorola (estudio completo + mezcla + composición + codificación final + transmisión) → plataformas.**

La laptop no debe funcionar como OBS, no debe componer la escena final y no debe enviar el directo final a YouTube, Twitch, Kick u otros destinos. El teléfono debe seguir emitiendo aunque el usuario cambie de pantalla dentro de la app o bloquee el dispositivo, dentro de las restricciones de Android.

## Responsabilidades de cada dispositivo

### Laptop — puente de fuentes

La laptop debe:
- Ejecutar el juego y las aplicaciones habituales del usuario.
- Descubrir y ofrecer fuentes seleccionables: ventanas/juegos, cámara web, micrófono y audio del sistema.
- Permitir incorporar fuentes de navegador, incluida la selección de una pestaña individual cuando se implemente esa integración. Enumerar ventanas de Windows no equivale a enumerar pestañas del navegador.
- Capturar y enviar únicamente las fuentes que el usuario active desde el Motorola.
- Mantener cada fuente independiente, para que activar o detener cámara/micrófono no reinicie el juego ni otras señales.
- Exponer estados reales: disponible, iniciando, activa, sin señal, desconectada o error.
- Transportar las señales por USB primero y, posteriormente, por una conexión Wi-Fi local autenticada y cifrada.

La laptop NO debe:
- Crear la composición final ni decidir el diseño de escenas.
- Mezclar de forma irreversible juego, cámara y micrófono.
- Dibujar overlays, alertas, textos o transiciones del directo final.
- Codificar el programa final de emisión.
- Gestionar claves de plataformas ni publicar el RTMP/RTMPS final.
- Ser necesaria para cambiar escenas, niveles de audio o destinos desde el teléfono.

### Una precisión técnica sobre el transporte de vídeo

Para mover vídeo por USB o Wi-Fi con una calidad y latencia razonables, las imágenes capturadas normalmente necesitan comprimirse antes de viajar al teléfono. Esa compresión de transporte no es la emisión final. La ruta preferida es usar captura eficiente y codificación por hardware en la laptop cuando las pruebas demuestren que no perjudica el juego; nunca convertir FFmpeg/x264 por CPU en la ruta normal.

El teléfono debe recibir, decodificar y utilizar cada fuente para producir la escena final. El diseño debe medir el coste de la captura y compresión de transporte en la laptop y permitir ajustar resolución/FPS/bitrate por fuente. No se debe prometer carga cero en la laptop: capturar y enviar una fuente requiere recursos. La meta es que ese trabajo sea mínimo, independiente de la emisión y no produzca pérdida perceptible de rendimiento en el juego.

## Motorola — estudio y motor de transmisión

El teléfono debe ser responsable de:
- Catálogo, selección, inicio y parada de fuentes de la laptop.
- Escenas y lienzos horizontal/vertical.
- Composición de varias fuentes de vídeo, orden de capas, posición, escala y recorte.
- Cámara y micrófono opcionales, habilitables por directo.
- Mezcla de micrófono, audio del juego y audio del sistema, con volúmenes y sincronización independientes.
- Overlays, textos, alertas, transiciones y elementos visuales.
- Vista previa, control de escenas y cambio de escena durante el live.
- Codificación final de vídeo/audio mediante el hardware disponible en Android.
- Conexión, estado, reconexión y transmisión RTMP/RTMPS a los destinos.
- Multistreaming, perfiles por destino y protección de claves con Android Keystore.

El servicio de emisión debe mantener el trabajo fuera de la pantalla de control y sobrevivir a cambios de Activity. Vista previa y salida final deben compartir, cuando sea técnicamente viable, una única ruta de decodificación por fuente; no se deben crear decodificadores duplicados sin medir y justificar su coste.

## Experiencia de uso esperada

1. El usuario abre MultiLike Studio en el Motorola y conecta la laptop.
2. Desde el teléfono elige el juego/ventana, pestaña, cámara, micrófono y sonidos que quiera usar.
3. Activa solo las fuentes necesarias para ese live. Puede transmitir sin cámara ni micrófono.
4. Organiza la escena desde la pantalla táctil: mueve, escala, recorta y ordena fuentes; añade overlays.
5. Configura los destinos y pulsa Iniciar directo desde el teléfono.
6. Durante la emisión puede cambiar escenas, activar/desactivar cámara o micrófono y ajustar audio sin depender de una interfaz de OBS en la laptop.

## Estado real de la implementación en la rama studio/core-engine

Lo que ya existe en el laboratorio:
- Agente Windows de control local accesible mediante ADB reverse USB.
- Catálogo de ventanas, cámaras, micrófonos y audio del sistema.
- Inicio/parada independiente de publishers por fuente.
- Streams RTSP separados para vídeo y audio.
- Android recibe fuentes de laptop, ofrece un lienzo 16:9 con hasta dos capas de vídeo y permite moverlas/escalarlas.
- Android mezcla pistas de audio de laptop y produce una salida RTMP/RTMPS desde el teléfono a un destino.
- Perfiles de salida H.264 adaptativos y reconexión acotada.

Limitaciones conocidas que NO deben presentarse como funciones terminadas:
- La captura de ventanas/juegos usa GDI provisional.
- Los feeds de vídeo de Windows usan FFmpeg y H.264 Quick Sync para compresión de transporte. Es trabajo adicional en la laptop, aunque no sea el encoder final del directo.
- El catálogo actual enumera ventanas de aplicaciones; no identifica cada pestaña de Chrome/Edge como fuente independiente.
- El estudio actual admite como máximo dos fuentes de vídeo, dos pistas de audio, un lienzo horizontal y un destino RTMP por sesión.
- La previsualización y el servicio de emisión pueden crear decodificadores RTSP separados para una misma fuente.
- No hay validación física suficiente de sincronía, latencia, FPS sostenidos, temperatura ni estabilidad prolongada en el Motorola. CI verde no prueba estos puntos.

## Prioridades para corregir y continuar

1. Mantener intacta la separación de responsabilidades descrita arriba.
2. Medir la carga del juego con captura/compresión de fuentes activas y reemplazar GDI por Windows Graphics Capture/D3D11, comparando rendimiento real.
3. Reducir el trabajo de transporte y hacer sus parámetros ajustables por fuente, priorizando aceleración por hardware y estabilidad del juego.
4. Unificar la decodificación para que preview y compositor no dupliquen trabajo innecesariamente.
5. Validar en Motorola una sesión completa con juego, audio, cámara opcional, sincronía, latencia, temperatura y reconexión.
6. Ampliar el selector de fuentes para pestañas individuales de navegador y más ventanas/capas.
7. Completar escenas verticales/horizontales, overlays, controles profesionales y persistencia.
8. Añadir multistreaming desde el teléfono, con gestión independiente por destino y sin enviar el RTMP final desde Windows.
9. Implementar pairing Wi-Fi autenticado/cifrado después de estabilizar el enlace USB.

## Regla de aceptación

Una tarea solo se considera terminada cuando el código, pruebas automatizadas y validación de integración correspondiente respaldan su estado. No declarar calidad, cero lag, estabilidad ni compatibilidad de hardware basándose únicamente en que el APK compila.