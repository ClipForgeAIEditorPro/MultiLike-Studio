# Validación de esta entrega

Ejecutado en Linux: FFmpeg generó un clip sintético de 2 segundos con H.264 (1280×720, 30 fps) y AAC (48 kHz); ffprobe verificó los streams. YAML de configuración y workflow y XML del manifiesto se analizaron sintácticamente. La prueba de FFmpeg usó libx264 local, no QSV ni RTSP.

Verificado por GitHub Actions:
- `Android lab APK`, ejecución 50379029441, commit `bb1e29d`: `:app:testDebugUnitTest`, `:app:assembleDebug` y publicación del artefacto `studio-lab-apk` completadas correctamente. Incluye RootEncoder 2.8.2 y el primer emisor RTMP de cámara + micrófono.
- `Core Windows`, ejecución 50379029352, mismo commit: validación sintáctica PowerShell, compilación CMake x64 del helper WASAPI y publicación del artefacto completadas correctamente.

Pendiente de validar físicamente: instalar/ejecutar el APK en Motorola, permisos/preview de cámara y micrófono, emisión RTMP por túnel ADB hacia MediaMTX y recepción VLC por RTSP, WASAPI con un dispositivo de salida real, Desktop Duplication, QSV en el i5/UHD 620, sincronización A/V, reconexión, segundo plano y carga térmica. No se han medido latencia, FPS sostenidos ni temperatura en el dispositivo.

## 0.2
- Probado en Linux: MediaMTX 1.12.3 con este mediamtx.yml recibe y entrega H.264 720p + AAC 48 kHz por RTSP (libx264).
- Sin probar: SETUP.ps1 en Windows, instalación del APK en el Motorola, buffer corto y estabilidad de reproducción en el dispositivo.


## Audio de sistema (rama studio/core-engine)
- Integración añadida: FFmpeg recibe PCM s16le estéreo a 48 kHz desde el helper WASAPI por stdin; opción para mezclarlo con un micrófono DirectShow y codificar una sola pista AAC.
- CI valida sintaxis PowerShell y compila el helper nativo. Pendiente: prueba de captura WASAPI en Windows con endpoint real, comprobación de sincronía A/V, recepción en Motorola y medición prolongada. No declarar audio real validado hasta completar esas pruebas.


## 0.4 — servicio de emisión Android
- Añadido `RtmpCameraStreamService`: el servicio posee RootEncoder, la cámara y el micrófono; la Activity se enlaza al servicio y puede salir sin liberar una transmisión activa.
- Declarados los permisos `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CAMERA` y `FOREGROUND_SERVICE_MICROPHONE`, junto con el tipo de servicio `camera|microphone`.
- La notificación persistente ofrece una acción explícita **Detener**. La clave RTMP no se incluye en el texto de notificación ni en diagnósticos.
- Versión Android configurada en `0.4.0-lab` (`versionCode 4`).
- CI del commit de esta iteración pendiente de resultado al redactar esta validación. La compilación por sí sola no verifica el comportamiento del servicio.
- Pendiente de prueba física: empezar RTMP, enviar la app al fondo/bloquear pantalla, reabrir el estudio, confirmar continuidad de recepción y detener desde la notificación. Probar también rechazo de permisos y desconexión de red. No declarar validado segundo plano ni estabilidad hasta realizarlo en el Motorola.

- Se detectó que RootEncoder 2.8.2 registra comandos RTMP que pueden contener el nombre de flujo. La app ahora activa R8 también en `debug` y aplica reglas para retirar las llamadas `android.util.Log` en `debug` y `release`. El build CI actualizado debe confirmar que el APK se empaqueta correctamente con esas reglas; no distribuir el APK anterior a esta corrección.

 
## 0.5 — captura de pantalla/juego con MediaProjection
- Añadida acción **Capturar pantalla / juego** con consentimiento del sistema Android por sesión.
- El servicio inicia el tipo foreground `mediaProjection` antes de recuperar el token y conecta `ScreenSource` a la misma salida RTMP mediante `changeVideoSource` de RootEncoder.
- Añadido retorno explícito a cámara. Si Android termina la proyección (control de sistema, bloqueo o revocación), la salida RTMP se detiene por privacidad y nunca cambia automáticamente el directo a cámara. Si el estudio sigue visible, se recupera únicamente la vista previa de cámara; si está en segundo plano, se liberan los recursos.
- El audio sigue usando micrófono; captura de audio interno del juego no incluida en este bloque.
- Añadido `FOREGROUND_SERVICE_MEDIA_PROJECTION` y tipo `mediaProjection` al servicio.
- Versión Android configurada en `0.5.0-lab` (`versionCode 5`).
- `Android lab APK`, ejecución 50384834318, commit `781bbdc`: `:app:testDebugUnitTest`, `:app:assembleDebug` con R8 y publicación del artefacto `studio-lab-apk` completados correctamente. APK generado y verificado localmente como paquete ZIP válido. La compilación no sustituye la prueba física: siguen pendientes permiso real, selección app/pantalla, orientación, retorno a cámara, parada desde el control de Android y recepción RTMP en el Motorola.

 
## 0.6 — mezcla de audio interno + micrófono
- En Android 10+ la captura de pantalla crea `MixAudioSource` de RootEncoder con la misma sesión MediaProjection y combina `USAGE_MEDIA`, `USAGE_GAME` y `USAGE_UNKNOWN` con el micrófono.
- La integración de audio es tolerante a fallos: si el origen mixto no se crea o la política de la app de origen bloquea playback capture, la imagen de pantalla continúa y se conserva la entrada del micrófono.
- Al volver a cámara, detener desde el estudio/notificación o recibir la revocación del sistema, el servicio cambia la fuente de audio de vuelta al micrófono antes de liberar la proyección.
- El estado del estudio distingue pantalla + juego + micrófono de pantalla + micrófono.
- Preparación AAC usa cancelación de eco y supresión de ruido activadas, recomendadas por RootEncoder para `MixAudioSource`.
- Versión Android configurada en `0.6.0-lab` (`versionCode 6`).
- `Android lab APK`, ejecución 50385703681, commit `c4811b8`: `:app:testDebugUnitTest`, `:app:assembleDebug` con R8 y publicación del artefacto `studio-lab-apk` completados correctamente. APK descargado y verificado como paquete válido (SHA-256 `2b61baa3dbed9dd224f326b1f5d3e6202b4ea83ae1c58bb4426a26ed1c7859b8`). Pruebas físicas pendientes: juego con AudioPlaybackCapture permitido y bloqueado, juego con micrófono ocupado, balance/recorte de audio, rotación y revocación de MediaProjection en Motorola Android 16.


## 0.7 — reconexión RTMP con backoff
- Configurado el cliente de RootEncoder con hasta cinco reintentos por sesión y lectura/pings para detectar desconexiones.
- Política de espera exponencial: 1 s, 2 s, 4 s, 8 s y 8 s. Se reinicia el presupuesto cuando el servidor vuelve a aceptar la conexión.
- Errores de destino mal formado, autenticación, HTTP/RTMP 401/403 y rechazo del servidor no se reintentan.
- La parada manual, parada desde notificación y revocación de MediaProjection desactivan los reintentos antes de desconectar.
- Si se agota el presupuesto, el servicio detiene el encoder, libera la captura de pantalla si estaba activa, quita la notificación foreground y deja el estudio listo para un inicio manual.
- Mensajes de reconexión no muestran endpoint ni clave RTMP.
- Se añadieron pruebas unitarias a `RtmpRetryPolicyTest` para tiempos, límite de intentos, errores no reintentables y fallos transitorios.
- Versión Android configurada en `0.7.0-lab` (`versionCode 7`).
- CI Android para este commit pendiente. Prueba física pendiente en Motorola: apagar Wi-Fi/datos durante emisión, recuperar conexión antes del límite, probar agotamiento, credenciales incorrectas, parada manual durante un reintento y comportamiento con MediaProjection activa.


## 0.7 — reconexión RTMP con backoff
- Configurado el cliente RootEncoder con hasta cinco reintentos por sesión, detección de fallo de lectura y pings RTMP.
- Espera exponencial: 1 s, 2 s, 4 s, 8 s y 8 s; el presupuesto se reinicia al recuperar conexión.
- No reintenta destinos mal formados, fallos de autenticación, 401/403 ni rechazos explícitos del servidor.
- Parada manual, acción de notificación y revocación de MediaProjection desactivan reintentos antes de desconectar.
- Al agotarse los reintentos se detiene el encoder y se libera MediaProjection; el estudio queda preparado para un inicio manual.
- Los mensajes de reconexión nunca incluyen URL ni clave RTMP.
- Pruebas unitarias nuevas en `RtmpRetryPolicyTest`: backoff, límite, errores no reintentables y fallos transitorios.
- Versión Android configurada en `0.7.0-lab` (`versionCode 7`).
- CI pendiente para el commit final. Prueba física pendiente en Motorola: apagar Wi-Fi/datos, recuperar conexión antes del límite, agotar intentos, probar clave incorrecta, detener durante reconexión y combinar desconexión con MediaProjection.

- `Android lab APK`, ejecución 50388019066, commit `5c28edc`: tests unitarios, `assembleDebug` con R8 y publicación de artefacto completados correctamente. APK 0.7.0 descargado y comprobado (SHA-256 `d15e8acac8780fd081b992b85676bce3b68cca47dcb4f42c0619d29705423505`).


## 0.8 — perfiles de video con fallback automático
- Se elimina la dependencia de un único perfil fijo 720p. El servicio intenta crear un encoder nuevo por cada perfil, en orden de calidad y recursos: 1280×720 30 fps / 2.5 Mbps; 960×540 30 fps / 1.6 Mbps; 854×480 30 fps / 1.0 Mbps; 640×360 30 fps / 700 kbps.
- Se conserva el primer perfil cuya preparación H.264 devuelve éxito; cada intento fallido libera su instancia antes de probar el siguiente.
- El estudio muestra la resolución y FPS seleccionados. El perfil elegido también se adjunta al estado de conexión de forma segura, sin imprimir URL o clave.
- La política de perfiles es código puro con pruebas unitarias de orden, dimensiones pares, FPS/bitrate válidos y reducción del bitrate.
- Versión Android configurada en `0.8.0-lab` (`versionCode 8`).
- CI Android de 0.8 pendiente. En el Motorola falta verificar cuál perfil elige realmente, estabilidad durante 10–20 min, temperatura/uso de CPU, orientación de pantalla y cambio de cámara/pantalla.
