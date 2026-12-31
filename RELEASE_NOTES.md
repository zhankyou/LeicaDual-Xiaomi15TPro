# LeicaDual 15T Pro v3.2.0 — Hybrid External Noise Reduction & Main Voice Isolation (Native HW DSP + On-Device STFT)

> **English & Español · Free & Open-Source Software created by [zhankyou](https://github.com/zhankyou) & Pecorine**

---

### English — What's New in `v3.2.0`
- **Hybrid External Noise Reduction & Main Voice Isolation (Works on ALL Android 10–16 Phones)**:
  - **Stage 1 — Native Hardware Audio DSP & Beamforming**: Automatically activates hardware `NoiseSuppressor`, `AutomaticGainControl`, `AcousticEchoCanceler`, and API 29+ directional microphone beamforming (`MicrophoneDirection.MIC_DIRECTION_TOWARDS_USER` for Front/Dual vlogs, `AWAY_FROM_USER` for Rear single mode) whenever supported by the device's Audio HAL.
  - **Stage 2 — On-Device Real-Time STFT Wiener Voice Processor (`48 kHz`)**: Runs directly on the phone's CPU (<0.5% load, ~5.3 ms latency, zero dependencies) using a 2nd-order Butterworth wind/rumble High-Pass filter (`85 Hz / 115 Hz`), a 512-point exact-COLA `sqrt-Hann` STFT Wiener denoiser with vocal-formant protection (`280 Hz – 3,750 Hz`), and a soft-knee main-voice priority expander that suppresses distant background chatter and room reverb between words.
  - **3 Modes in Settings → *Audio: Reducción de Ruido y Voz Principal***:
    - **`Natural (OFF)`**: Untouched ambient audio (`CAMCORDER`, ideal for concerts & music).
    - **`Ruido Híbrido (NR+)`** *(default)*: Native DSP + gentle street/wind spectral cleaning.
    - **`Aislar Voz (VOZ)`**: Maximum main-voice isolation (`VOICE_COMMUNICATION` + directional beamforming + strong STFT Wiener + soft-knee voice expander).
  - **Live Hardware Audio Diagnostics**: Displays native `NoiseSuppressor`, `AGC`, `EchoCancel`, and beamforming support directly inside the Camera2 Hardware Diagnostic report.
- **Includes All `v3.1.0` Upgrades**:
  - Vertical Front Camera Lock when phone is held horizontally (Left or Right), universal non-Xiaomi/non-Leica Camera2 compatibility (API 29 zoom fallback, dual-`AudioRecord` fix, `SESSION_HIGH_SPEED` 120fps, clean non-concurrent fallback, hardware-aware Pro UI, dynamic `2x/3x/5x/10x` sub-lenses, native HD JPEG, fixed 8K landscape buffer), and the 6-layer verifiable open-source provenance seal (upgrades seamlessly over `v3.1.0` with the same RSA-4096 certificate).

---

### Español — Novedades en `v3.2.0`
- **Reducción de Ruido Externo y Aislamiento de Voz Principal Híbrido (Android 10–16 Universal)**:
  - **Etapa 1 — DSP Nativo por Hardware y Beamforming del Teléfono**: Activa automáticamente `NoiseSuppressor`, `AutomaticGainControl`, `AcousticEchoCanceler` y beamforming direccional de micrófonos API 29+ (`TOWARDS_USER` en Frontal/Dual o `AWAY_FROM_USER` en Trasera) en los equipos cuyo Audio HAL lo soporta.
  - **Etapa 2 — Procesador Espectral STFT Wiener en Tiempo Real en el Propio Equipo (`48 kHz`)**: Funciona en el 100% de los Android 10+ con <0.5% CPU y ~5.3 ms de latencia: filtro paso-alto Butterworth contra viento/tráfico (`85 Hz / 115 Hz`), reducción espectral STFT Wiener de 512 puntos con protección de formantes de voz (`280 Hz – 3,750 Hz`) y expansor suave con prioridad para la voz principal cercana.
  - **3 Modos en Ajustes → *Audio: Reducción de Ruido y Voz Principal***:
    - **`Natural (OFF)`**: Audio ambiente puro sin filtro (ideal para música y conciertos).
    - **`Ruido Híbrido (NR+)`** *(por defecto)*: DSP nativo + limpieza espectral equilibrada de viento y calle.
    - **`Aislar Voz (VOZ)`**: Aislamiento máximo de voz principal (`VOICE_COMMUNICATION` + beamforming direccional + STFT Wiener fuerte + atenuación de voces externas).
  - **Diagnóstico de Audio Hardware**: Muestra en el informe técnico qué efectos DSP nativos (`NoiseSuppressor`, `AGC`, `EchoCancel`) soporta tu dispositivo.
- **Incluye Todas las Mejoras de `v3.1.0`**:
  - Cámara frontal siempre vertical al girar en horizontal (izquierda o derecha), compatibilidad universal fuera de Xiaomi/Leica, fotos HD JPEG nativas, High-Speed 120fps y sello oculto de autoría libre (se instala directo encima de `v3.1.0` sin desinstalar).
