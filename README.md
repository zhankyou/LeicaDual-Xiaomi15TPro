# LeicaDual 15T Pro (`HyperDualCam`) — Grabación Dual y Cámara Pro para Xiaomi 15T Pro

Aplicación nativa Android (`Camera2 API Level 3` + `OpenGL ES 2.0` + `MediaCodec`/`MediaMuxer`) diseñada específicamente para desbloquear **grabación de video dual simultánea** y **controles de cine estilo Leica** en el **Xiaomi 15T Pro** (MediaTek Dimensity 9400+ / Imagiq 1090 ISP, HyperOS 2 / HyperOS 3, Android 15/16), donde Xiaomi omitió el modo *"Vídeo dual"* en la app de cámara de fábrica.

---

## ✨ Características Principales

### 1. Motor de Grabación Dual Multi-Cámara (`Camera2` + `EGL14`)
- **Dual Trasera + Frontal (Modo Vlog / Reacción)**: Abre en paralelo la cámara lógica trasera Leica (`0`) y la cámara frontal de 32 MP (`1`), incluso cuando la ROM no publica la bandera `FEATURE_CAMERA_CONCURRENT`.
- **Dual 2 Lentes Traseros Simultáneos**: Consulta automáticamente `CameraCharacteristics.getPhysicalCameraIds()` y sensores auxiliares para abrir flujos físicos dobles (ej. `23mm Principal` + `115mm Telefoto 5x` o `15mm Ultra Gran Angular`) dentro de una `SessionConfiguration` unificada cuando el HAL de HyperOS expone IDs físicos.
- **Fallback sin cortes en vivo**: Si el ISP bloquea el segundo flujo a una resolución concreta, negocia automáticamente `720p30` concurrente o habilita cambio instantáneo `A ↔ B` sobre OpenGL sin cortar el archivo MP4.
- **2 Modos de Guardado a elección**:
  - **1 MP4 Combinado en tiempo real**: Graba la composición `PiP` (ventana flotante arrastrable, redimensionable con pellizco, rectangular/circular/marco Leica) o **Pantalla Dividida 50/50** (Vertical para Reels/TikTok o Lado a Lado).
  - **2 Archivos MP4 Separados (`CamA` + `CamB`)**: Ejecuta dos codificadores de hardware `MediaCodec` independientes en paralelo con **audio AAC sincronizado** para edición multicámara en DaVinci Resolve, Premiere o CapCut.

### 2. Ópticas Dedicadas Xiaomi 15T Pro & Sistema Master-Lens
- **Saltos focales nativos (`Vario-Summilux 15–115mm`)**:
  - `0.6x` · **15mm f/2.2** (Ultra Gran Angular 120°)
  - `1x` · **23mm f/1.62** (Sensor Principal 50MP Light Fusion 900 OIS)
  - `2x` · **46mm** (Recorte sin pérdida del sensor de 50MP)
  - `5x` · **115mm f/3.0** (Telefoto Periscópico Leica 5x OIS)
  - `10x` · **230mm** (Zoom híbrido de nivel óptico)
- **Modo Master-Lens Retrato/Documental**: Accesos directos a `35mm`, `50mm`, `90mm` y `115mm`, más control independiente de zoom para **Cámara A** o **Cámara B**.

### 3. Estabilización y Ciencia de Color Estilo Leica en GPU
- **Estabilización configurable**:
  - `UltraSteady (OIS + EIS)`: Combina estabilización óptica por hardware (`LENS_OPTICAL_STABILIZATION_MODE_ON` en 23mm y 115mm) con estabilización electrónica de video/vista previa (`PREVIEW_STABILIZATION` / `VIDEO_STABILIZATION_MODE_ON`).
  - `Óptico Puro (OIS)`: Sin recorte electrónico, ideal para aprovechar todo el sensor.
  - `Desactivado`: Ideal para trípode o gimbal.
- **Perfiles de Color GLSL en Tiempo Real**:
  - **Leica Vibrant (`LEICA VIV`)**: Microcontraste intenso y colores vivos.
  - **Leica Authentic (`LEICA AUT`)**: Caída suave en altas luces, sombras profundas y viñeteo óptico clásico.
  - **Leica Monochrome HC (`LEICA B&W`)**: Blanco y negro de alto contraste inspirado en haluro de plata.
  - **Cinema Flat Log (`M-LOG`)**: Curva logarítmica plana para etalonaje profesional.
- **Captura de Foto Instantánea con Marco EXIF estilo Leica** incluso durante la grabación de video sin interrumpir el clip.

### 4. Controles Manuales Pro & Monitores de Cine
- **Exposición y Enfoque Manual (`Camera2 Level 3`)**: ISO (`50–6400`), Velocidad de obturación (`1/4000s – 1/30s`), Balance de blancos (`AWB / 3200K / 4000K / 5500K / 6500K / 7500K`), Compensación `EV` (`-3.0` a `+3.0`), Bloqueo `AE/AF`, Enfoque manual en dioptrías (`MF`) y Tap-to-Focus.
- **Calidad Pro**: Códec `HEVC H.265` o `AVC H.264`, bitrate configurable de `20 Mbps` a `100 Mbps`, hasta `4K 60fps` y perfil `HDR 10-bit HLG` en modo de cámara única.
- **Monitores en pantalla** (visibles en vista previa sin ensuciar el video grabado):
  - Histograma Luma de 32 bandas en tiempo real
  - Cebras de sobreexposición (`95% IRE`)
  - Focus Peaking en rojo Leica (`#E2001A`)
  - Nivel giroscópico de horizonte de doble eje
  - Vúmetro de audio `dBFS` en vivo
  - **Inspector Hardware Camera2** integrado (`⚙ Ajustes / HW -> Ver Informe Completo`).

> **Nota técnica transparente sobre HyperOS**: Los algoritmos internos cerrados firmados para el paquete del sistema `com.android.camera` de Xiaomi (LUTs propietarias internas de fábrica o modos 8K privados del fabricante) no son accesibles para apps de terceros por seguridad de Android. Esta app aprovecha el **100% del estándar abierto `Camera2 Level 3`**, `DynamicRangeProfiles.HLG10`, estabilización `OIS+EIS` del hardware y shaders `OpenGL ES 2.0` propios inspirados en la estética Leica.

---

## 📦 Compilación desde Código Fuente

```bash
./gradlew testReleaseUnitTest assembleRelease
```

El archivo instalable se genera en:
`app/build/outputs/apk/release/app-release.apk`

## 📱 Instalación en tu Xiaomi 15T Pro
1. Descarga `LeicaDual-Xiaomi15TPro-v1.0.0.apk` en tu teléfono.
2. Ábrelo desde el navegador o el gestor de **Archivos** de HyperOS y acepta *"Instalar aplicaciones desconocidas"* si es la primera vez.
3. Concede permisos de **Cámara** y **Micrófono** al abrir la app.
4. Los videos se guardan automáticamente en `Películas/HyperDualCam` (visibles al instante en la Galería de Xiaomi) y las fotos en `DCIM/HyperDualCam`.
