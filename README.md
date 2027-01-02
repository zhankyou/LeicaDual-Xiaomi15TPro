# DualLens Pro (`v4.0.0`) — Dual-Camera Cinema Studio, Voice Isolation & Bento Glass UIX

> **[English](#english) · [Español](#español) · [Interactive HTML Demo](docs/showcase.html) · [Política de Privacidad](PRIVACY_POLICY.md) · [Seguridad](SECURITY.md)**
>
> **Native Android Camera2 Level 3 + OpenGL ES 2.0 + Multi-Stream MediaCodec/MediaMuxer + 48 kHz STFT Voice DSP (Zero AndroidX)**
>
> **Universal Android 10–16 Dual-Camera App** (`com.duallens.pro`, Play Store–ready naming without third-party trademarks), calibrated for Xiaomi, Samsung Galaxy, Google Pixel, OnePlus, Motorola, Vivo, Sony & Honor.
>
> **100% Free & Open-Source Software** created by **Pecorine** & **[zhankyou](https://github.com/zhankyou)** (*Not For Sale / Gratis*).

---

## Visual UIX Preview (`v4.0.0` — Bento Grid · Glassmorphism · Neumorphism · Gradient Mesh · Parallax)

<table>
  <tr>
    <td align="center" width="33%">
      <img src="docs/mockups/viewfinder_duallens.jpg" alt="DualLens Pro Viewfinder" width="250" /><br/>
      <strong>1. Visor Dual + PiP Vertical + Parallax</strong><br/>
      <sub>Glassmorphism · Neumorphic Shutter · Count-Up Focal</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/mockups/bento_settings_studio.jpg" alt="DualLens Studio Bento Settings" width="250" /><br/>
      <strong>2. DualLens Studio (Bento Grid)</strong><br/>
      <sub>Gradient Mesh · Shrink Header · Tilt-In · Audio Voz</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/mockups/bento_gallery_actions.jpg" alt="DualLens Visual Gallery" width="250" /><br/>
      <strong>3. Galería Bento (Ver · Enviar · Borrar)</strong><br/>
      <sub>Stacking Cards · Count-Up · Confirmación Segura</sub>
    </td>
  </tr>
</table>

> **Demo interactivo en navegador:** abre **[`docs/showcase.html`](docs/showcase.html)** para probar las 8 animaciones (`Zoom out`, `Blur in`, `Snap`, `Stacking`, `Shrink header`, `Tilt in`, `Count up`, `Mask reveal`) y los 5 sistemas visuales (`Bento Grid`, `Glassmorphism`, `Neumorphism`, `Gradient Mesh`, `Parallax`).

---

<a name="espanol"></a>
## Español

### ¿Qué Incluye `DualLens Pro v4.0.0`?

1. **Rediseño UIX Completo (Bento Grid + Glassmorphism + Neumorphism + Gradient Mesh + Parallax):**
   - **8 mecánicas de movimiento integradas** en [UiMotionAndDesignSystem.kt](app/src/main/java/com/hyperdualcam/xiaomi15tpro/UiMotionAndDesignSystem.kt): `Zoom out`, `Blur in` (con `RenderEffect` en Android 12+ + FBO GLSL 60fps), `Snap` háptico, `Stacking` escalonado, `Shrink header` al hacer scroll, `Tilt in` 3D en tarjetas Bento, `Count up` numérico (mm focal, bitrate Mbps, contador de galería) y `Mask reveal` circular.
   - **Parallax giroscópico sutil** en las cápsulas flotantes del visor sin obstruir el encuadre.
2. **Galería Visual Bento con Previsualizar, Enviar y Borrar:**
   - Miniaturas reales en cuadrícula Bento 2 columnas con insignias (`MP4`, `MASTER`, `WEBM`, `RAW`, `JPG`) y duración.
   - Cada captura permite **Previsualizar** en el visor nativo `MediaPreviewActivity`, **Enviar/Compartir** (`ACTION_SEND`) y **Borrar permanentemente** con confirmación de seguridad y soporte completo para Android 10–16 Scoped Storage (`MediaStore.createDeleteRequest`).
3. **Grabación Dual Simultánea + Cámara Frontal Siempre Vertical en Horizontal:**
   - Dual Trasera + Frontal (`B+F`) y Dual 2 Lentes Traseros (`2×R`) con guardado hasta en **3 archivos a la vez (`3 VID`)** en `MP4 Estándar`, `MP4 Master Pro` (hasta 200 Mbps) y `WebM (VP9 + Opus)`.
   - Al inclinar el celular en horizontal hacia la **izquierda o derecha**, la ventana PiP frontal permanece vertical y las grabaciones `Frontal B` y `Pro Única: Frontal` se guardan siempre en **vertical 9:16 derecho** sin distorsión.
4. **Reducción de Ruido Externo y Aislamiento de Voz Principal (`OFF · NR+ · VOZ`):**
   - Combina **DSP hardware nativo** (`NoiseSuppressor`, `AGC`, `AcousticEchoCanceler` + beamforming direccional `MicrophoneDirection` API 29+) con un **procesador espectral STFT Wiener de 512 puntos en tiempo real (48 kHz)** en el propio dispositivo.
5. **Privacidad, Seguridad y Compatibilidad Universal (Android 10–16):**
   - 100% procesamiento local, sin permiso de `INTERNET`, sin rastreo ni SDKs de terceros. Consulta nuestra **[Política de Privacidad](PRIVACY_POLICY.md)** y **[Política de Seguridad](SECURITY.md)** (también integradas dentro de la app).

---

<a name="english"></a>
## English

### Core Highlights (`v4.0.0`)
- **Modern Camera UIX**: Bento Grid Studio Settings & Visual Gallery, OpenGL 60 fps Glassmorphism, tactile dark-cinema Neumorphism, Gradient Mesh backdrops, gyroscopic Parallax HUD, and all 8 motion mechanics (`Zoom out`, `Blur in`, `Snap`, `Stacking`, `Shrink header`, `Tilt in`, `Count up`, `Mask reveal`).
- **Full Visual Gallery Actions**: Preview, Share/Send, and permanently Delete photos & videos with confirmation and Android 10–16 Scoped Storage compliance (`MediaStore.createDeleteRequest`).
- **Universal Dual-Camera Cinema Engine**: Concurrent Back+Front (`B+F`), Vertical Front Camera Lock when held horizontally (left or right), Hybrid Native + 48 kHz STFT Voice Isolation (`OFF · NR+ · VOZ`), 11 live GPU filters + Beauty Mode, Super Moon (`10x–100x`), native HD JPEG + true 14-bit `RAW (.dng)`, `SESSION_HIGH_SPEED` 120fps, and API 29 `SCALER_CROP_REGION` zoom.
- **Privacy & Security First**: Zero third-party SDKs, zero network permissions, 100% on-device processing. See [PRIVACY_POLICY.md](PRIVACY_POLICY.md) and [SECURITY.md](SECURITY.md).

### Build & Install
```bash
./gradlew clean testReleaseUnitTest assembleRelease
```
Download signed APKs from [**GitHub Releases**](https://github.com/zhankyou/LeicaDual-Xiaomi15TPro/releases).
