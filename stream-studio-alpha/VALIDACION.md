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
