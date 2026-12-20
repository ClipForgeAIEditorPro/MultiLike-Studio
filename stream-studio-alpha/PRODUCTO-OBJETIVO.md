# Contrato del producto — MultiLike Studio

## Objetivo principal

MultiLike Studio NO es el emisor del directo. Es un **receptor de fuentes y compositor de escenas en el Motorola**. El usuario crea una escena vertical en el teléfono, la deja a pantalla completa y utiliza la función de compartir pantalla de TikTok LIVE para que TikTok transmita esa salida.

Flujo obligatorio:

**PC (juego/navegador + webcam + micrófono + audio del PC) → USB → Motorola (recibir, componer y mostrar la escena 9:16) → TikTok LIVE (compartir pantalla del celular) → espectadores.**

No se debe exigir una clave RTMP, configurar destinos, iniciar un encoder de emisión ni publicar desde MultiLike. TikTok es el único responsable de emitir a sus espectadores.

## Responsabilidades de Windows

Windows funciona como capturador y puente de fuentes:
- Capturar de forma independiente la ventana del juego o navegador seleccionada.
- Capturar la webcam conectada a la PC como fuente de vídeo independiente.
- Capturar el micrófono conectado a la PC como pista de audio independiente.
- Capturar el audio del juego/sistema como otra pista independiente.
- Enviar únicamente las fuentes activadas por el usuario mediante el enlace USB.
- Exponer estados verificables de captura, codificación y envío.
- Utilizar aceleración de hardware para codificar las fuentes de vídeo cuando esté disponible (Intel Quick Sync en el equipo objetivo).

Windows NO debe:
- Componer la escena final ni dibujar overlays.
- Mezclar permanentemente juego, webcam y micrófono en un único vídeo.
- Codificar la salida final del directo.
- Gestionar credenciales de TikTok ni emitir RTMP/RTMPS.
- Exigir que el usuario abra una interfaz de OBS para operar las escenas.

La laptop no puede tener carga cero: capturar vídeo y comprimirlo para enviarlo por USB consume recursos. El objetivo es limitar ese trabajo a la captura y codificación de transporte por hardware, sin procesar ni emitir el directo final.

## Responsabilidades del Motorola

MultiLike Studio en Android debe:
- Conectar con Windows exclusivamente por USB/ADB reverse en la primera versión; sin servicios cloud ni configuración de router.
- Enumerar y activar/desactivar cada fuente por separado.
- Recibir y decodificar el juego/navegador y la webcam como fuentes de vídeo independientes.
- Recibir el micrófono y el audio del sistema como pistas independientes, con volumen ajustable.
- Mezclar y reproducir el audio recibido en Android usando una ruta compatible con la captura de audio del sistema que TikTok ofrece; validar la captura real en el Motorola.
- Componer las capas en un lienzo vertical 9:16 destinado a TikTok: posición, tamaño, recorte, orden, visibilidad y opacidad.
- Guardar escenas localmente y permitir recuperarlas.
- Ofrecer un modo **Salida TikTok** que muestre únicamente el lienzo compuesto a pantalla completa, sin menús ni controles del editor, mantenga la pantalla activa y conserve las fuentes mientras la app esté visible.
- Permitir volver al editor sin perder la conexión con las fuentes.

MultiLike NO debe:
- Abrir una emisión RTMP propia en el flujo normal.
- Administrar destinos, claves o multistreaming.
- Exigir dos lienzos o dos encoders de emisión.
- Depender de que la pantalla del editor permanezca visible durante la captura; el modo de salida debe ser una vista limpia de la escena.

## Flujo de uso esperado

1. Conectar el Motorola a la laptop con un cable USB de datos y autorizar la depuración USB.
2. Abrir el agente local de Windows.
3. Desde MultiLike, seleccionar la ventana/juego o navegador, webcam, micrófono y audio del PC que se usarán.
4. Activar las fuentes y comprobar sus vistas/medidores en el editor.
5. Preparar una sola escena vertical 9:16 para TikTok: juego como capa principal y webcam/otros elementos donde corresponda.
6. Guardar la escena y pulsar **Salida TikTok**.
7. En TikTok, iniciar LIVE con la modalidad de compartir pantalla/Mobile Gaming disponible para la cuenta, conceder la captura de pantalla y compartir la pantalla o la ventana de MultiLike según las opciones que muestre Android.
8. Mantener MultiLike en su modo de salida mientras TikTok comparte la pantalla. TikTok gestiona la emisión.

La disponibilidad de LIVE y de compartir pantalla depende de la cuenta, región y versión de TikTok. MultiLike no puede activar ni eludir permisos o requisitos de TikTok. Antes de considerar el flujo aceptado, hay que verificar que la cuenta del usuario dispone de esa modalidad.

## Transporte y captura

- Canal de control local del agente Windows: HTTP loopback accesible por ADB reverse.
- Transporte de vídeo: fuentes independientes H.264/RTSP sobre TCP a través de USB.
- Transporte de audio: pistas independientes; en Android se decodifican y mezclan para reproducirlas como audio multimedia del dispositivo.
- No se usan Wi-Fi, cloud, Cloudflare ni servicios externos en el camino de las fuentes.
- WGC requiere que la ventana no esté minimizada. Una ventana cubierta puede seguir siendo capturable, pero ciertos juegos reducen FPS cuando pierden el foco.

## Estado real conocido de la rama studio/core-engine

Hay componentes de laboratorio ya creados: agente local Windows, catálogo de fuentes, captura WGC, codificación Quick Sync, publicación RTSP por fuente, túnel ADB reverse, receptor/preview Android y controles de composición. No significa que el camino completo funcione: el usuario ha probado el APK y el vídeo no llega al celular de forma fiable.

Las métricas `captured_fps` de 44–52 FPS solo acreditan que el capturador obtiene fotogramas. No prueban que FFmpeg los publique, que MediaMTX los reciba, que el túnel USB los entregue ni que Android decodifique y los pinte. Esos puntos deben diagnosticarse por separado.

La interfaz y el modo de salida para TikTok todavía deben ajustarse a este contrato. Las funciones de emisión RTMP/multistream existentes son legado de laboratorio y NO forman parte del objetivo de producto solicitado.

## Criterios de aceptación

El proyecto no se considera funcional hasta que:
1. Windows envíe la ventana de juego/navegador y Android muestre vídeo real de forma continua.
2. La webcam llegue como una segunda fuente independiente y se pueda mover/redimensionar en el lienzo.
3. Micrófono y audio del juego lleguen por separado, se puedan ajustar y TikTok capture el audio esperado.
4. La escena 9:16 se vea correctamente en modo Salida TikTok a pantalla completa.
5. TikTok LIVE pueda compartir esa salida en la cuenta y Motorola reales del usuario.
6. Una prueba de al menos 30 minutos confirme continuidad, sincronía A/V, FPS, memoria y temperatura aceptables.

CI verde o un APK compilado no sustituyen estas pruebas físicas.
