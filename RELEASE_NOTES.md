# LeicaDual 15T Pro v1.0.1 — Edición Especial Xiaomi 15T Pro

### Correcciones en `v1.0.1`
- **Arranque 100% nativo y estable en HyperOS 2 / HyperOS 3**: Eliminado el proveedor intermedio `ProfileInstallerInitializer` de AndroidX que causaba cierre al abrir bajo optimización R8; migrado a `android.app.Activity` puro con `-dontobfuscate`.
- **GPU Arm Immortalis-G925 MC12**: Alineación estricta de `#extension GL_OES_EGL_image_external : require` y desconexión segura de `EGLSurface` al pausar o resumir la app.
- **Diagnóstico integrado**: Pantalla de captura de errores en tiempo de ejecución para facilitar soporte directo desde el teléfono.

### Funciones Principales
- **Grabación Dual Simultánea (`Camera2` + `OpenGL ES 2.0`)**:
  - Modo **Trasera + Frontal (Vlog / Reacción)** y modo **2 Lentes Traseros Simultáneos** (cuando el HAL expone sub-cámaras físicas).
  - Ventana flotante **PiP arrastrable y redimensionable** (`Borde Curvo`, `Círculo Vlog`, `Marco Leica`) y **Pantalla Dividida 50/50** (Vertical y Horizontal) con intercambio en vivo `A ↔ B` sin cortar el video.
- **Doble Modo de Guardado MP4**:
  - **1 MP4 Combinado** listo para compartir.
  - **2 MP4 Separados (`CamA` + `CamB`)** con audio AAC sincronizado para edición multicámara.
- **Ópticas Xiaomi 15T Pro & Sistema Master-Lens**:
  - Saltos directos `0.6x (15mm f/2.2)`, `1x (23mm f/1.62)`, `2x (46mm)`, `5x (115mm f/3.0)`, `10x (230mm)` y lentes clásicos `35mm`, `50mm`, `90mm`, `115mm`.
- **Estabilización y Perfiles Estilo Leica en Tiempo Real**:
  - Selector rápido **UltraSteady (OIS + EIS)**, **Óptico Puro (OIS)** y **Trípode (OFF)**.
  - Perfiles GLSL en vivo: `Leica Vibrant`, `Leica Authentic`, `Leica Monochrome HC`, `Cinema Flat Log` y fotos instantáneas con **Marco Óptico EXIF** durante la grabación.
- **Controles Manuales Pro & Monitores de Cine**:
  - ISO (`50–6400`), Obturación (`1/4000s – 1/30s`), WB, EV, Bloqueo `AE/AF`, Enfoque manual con **Focus Peaking**, **Cebras 95%**, **Histograma Luma**, **Nivel Giroscópico** y **Vúmetro de Audio dBFS**.
