# DualLens Pro v4.0.0 — Bento Grid UIX, 8 Motion Mechanics, Gallery (Preview/Send/Delete) & Privacy/Security

> **English & Español · Free & Open-Source Software created by [zhankyou](https://github.com/zhankyou) & Pecorine**

---

### Español — Novedades en `v4.0.0`
- **Nuevo Nombre Libre de Marcas Registradas (`DualLens Pro` · `com.duallens.pro`)**:
  - Renombrada para compatibilidad universal y publicación limpia en Google Play Store manteniendo calibración automática para Xiaomi, Samsung, Pixel, OnePlus, Motorola, Vivo y cualquier Android 10–16.
- **Rediseño UIX Completo (Bento Grid · Glassmorphism · Neumorphism · Gradient Mesh · Parallax)**:
  - Nuevo motor [UiMotionAndDesignSystem.kt](app/src/main/java/com/hyperdualcam/xiaomi15tpro/UiMotionAndDesignSystem.kt) con las **8 mecánicas de movimiento**: `Zoom out`, `Blur in` (`RenderEffect` API 31+ + GLSL 60fps), `Snap` elástico, `Stacking`, `Shrink header` al hacer scroll, `Tilt in` 3D en tarjetas Bento, `Count up` numérico (mm focal, bitrate Mbps, contador de galería) y `Mask reveal` circular.
  - Micro-Parallax giroscópico en el visor y fondos orgánicos `Gradient Mesh` en Ajustes, Galería y Visor.
- **Galería Visual Bento con Previsualizar, Enviar y Borrar**:
  - Cuadrícula visual de 2 columnas con miniaturas reales, insignias de formato y duración.
  - Botones directos de **Ver (Previsualizar)**, **Enviar (Compartir)** y **Borrar** (con confirmación segura en Galería y dentro de `MediaPreviewActivity`, usando `ContentResolver.delete` + `MediaStore.createDeleteRequest` en Android 11+).
- **Política de Privacidad y Seguridad + Demo HTML Interactivo**:
  - Añadidos [PRIVACY_POLICY.md](PRIVACY_POLICY.md), [SECURITY.md](SECURITY.md), hoja interna de Privacidad dentro de Ajustes, mockups en `docs/mockups/` y demo interactivo en [docs/showcase.html](docs/showcase.html).
- **Conserva todas las funciones Pro de `v3.x`**:
  - Aislamiento de voz híbrido (`NoiseSuppressor` + beamforming + STFT Wiener 48 kHz), cámara frontal siempre vertical al girar en horizontal (izquierda o derecha), grabación triple (`3 VID`), `MP4 Master`, `WebM VP9`, `RAW DNG`, fotos HD JPEG nativas y sello libre de autoría de 6 capas.

---

### English — What's New in `v4.0.0`
- **Trademark-Safe Rebrand (`DualLens Pro` · `com.duallens.pro`)** ready for universal Android 10–16 distribution and Play Store compliance.
- **Complete UIX Overhaul**: Bento Grid Settings Studio & Gallery, Glassmorphism, dark-cinema Neumorphism, Gradient Mesh backdrops, Gyro Parallax HUD, and all 8 motion mechanics (`Zoom out`, `Blur in`, `Snap`, `Stacking`, `Shrink header`, `Tilt in`, `Count up`, `Mask reveal`).
- **Full Gallery Management (Preview · Send · Delete)** both in the Visual Bento Gallery sheet and inside `MediaPreviewActivity`, with Android 10–16 Scoped Storage `MediaStore.createDeleteRequest` support.
- **Privacy & Security Policies + Interactive Showcase**: Added bilingual `PRIVACY_POLICY.md`, `SECURITY.md`, in-app Privacy sheet, visual UI mockups (`docs/mockups/`), and interactive browser demo (`docs/showcase.html`).
