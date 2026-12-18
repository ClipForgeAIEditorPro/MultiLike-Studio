# Validación de esta entrega

Ejecutado en Linux: FFmpeg generó un clip sintético de 2 segundos con H.264 (1280×720, 30 fps) y AAC (48 kHz); ffprobe verificó los streams. YAML de configuración y workflow y XML del manifiesto se analizaron sintácticamente. La prueba de FFmpeg usó libx264 local, no QSV ni RTSP.

Pendiente de ejecutar: compilación Gradle/Android, lint, ejecución PowerShell en Windows, compatibilidad de MediaMTX, Desktop Duplication, QSV, ADB reverse, reproducción real en Motorola, sincronización A/V y cualquier emisión RTMP. Sin mediciones de rendimiento de hardware.

## 0.2
- Probado en Linux: MediaMTX 1.12.3 con este mediamtx.yml recibe y entrega H.264 720p + AAC 48 kHz por RTSP (libx264).
- Sin probar: SETUP.ps1 en Windows, compilación del APK, buffer corto en el Motorola.


## Audio de sistema (rama studio/core-engine)
- Integración añadida: FFmpeg recibe PCM s16le estéreo a 48 kHz desde el helper WASAPI por stdin; opción para mezclarlo con un micrófono DirectShow y codificar una sola pista AAC.
- CI valida sintaxis PowerShell y compila el helper nativo. Pendiente: prueba de captura WASAPI en Windows con endpoint real, comprobación de sincronía A/V, recepción en Motorola y medición prolongada. No declarar audio real validado hasta completar esas pruebas.
