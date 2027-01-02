# Política de Seguridad / Security Policy — DualLens Pro

**Aplicación / Application:** DualLens Pro (`com.duallens.pro`)  
**Creadores / Creators:** Pecorine & [zhankyou](https://github.com/zhankyou) *(Free & Open-Source)*

---

## Arquitectura de Seguridad / Security Architecture

1. **Superficie de ataque mínima (Zero External Dependencies & Zero Network):**
   * La edición libre oficial no declara `android.permission.INTERNET` ni integra SDKs externos, eliminando vectores de exfiltración de datos, rastreo oculto o vulnerabilidades en dependencias de terceros.
2. **Aislamiento de Almacenamiento (Scoped Storage):**
   * Todas las lecturas, escrituras y eliminaciones de fotos/videos se ejecutan exclusivamente mediante `ContentResolver` y `MediaStore` con `IS_PENDING` atómico y confirmación del sistema (`MediaStore.createDeleteRequest` en Android 11+ cuando aplica).
   * Los `Intent` de compartir (`ACTION_SEND`) y abrir en reproductor externo (`ACTION_VIEW`) utilizan `ClipData.newRawUri` y `FLAG_GRANT_READ_URI_PERMISSION` acotados al archivo exacto seleccionado.
3. **Aislamiento de Fallos (`:crash_reporter`):**
   * Las trazas de error inesperadas se muestran localmente en un proceso aislado (`CrashReportActivity`) y **nunca se envían automáticamente por red**; solo se copian si el usuario pulsa explícitamente *"Copiar Error"*.
4. **Verificación Criptográfica y Autenticidad del APK Oficial:**
   * Los APKs oficiales publicados en GitHub Releases están firmados con **APK Signature Scheme v3 (RSA-4096 / SHA256withRSA)** y contienen un sello verificable de autoría libre (`OriginProvenanceSeal`, SHA-256 `46172e036da3a10622891c76bbde2de5f5c87efc9ac55b5d7f1efb2b06681a25`).
   * **Huella SHA-256 del certificado oficial de firma:**
     `4ef614dbe63dfd0a51d378feba30aab8f4a8778b920c465e906337afc91a5bf5`
   * **DN del certificado oficial:**
     `CN=Pecorine & zhankyou, OU=https://github.com/zhankyou, O=LeicaDual Free Open-Source (100% Gratis), L=OpenSource, C=ES`
   * Para verificar cualquier APK antes de instalarlo:
     ```bash
     apksigner verify --verbose --print-certs DualLensPro-v4.0.0.apk
     ```

## Versiones Soportadas / Supported Versions

| Versión | Soporte de Seguridad |
| :--- | :---: |
| `4.x` (`DualLens Pro`) | Activo |
| `3.x` (`LeicaDual 15T Pro`) | Mantenimiento crítico |
| `< 3.0` | Sin soporte |

## Reportar una Vulnerabilidad / Reporting a Vulnerability

Si encuentras un fallo de seguridad, manejo inseguro de archivos/URIs o permisos en esta aplicación:
1. Abre un reporte privado mediante **GitHub Security Advisories** en https://github.com/zhankyou/LeicaDual-Xiaomi15TPro/security/advisories (o un Issue marcado como `security` si no compromete a usuarios).
2. Incluye versión del APK, modelo de dispositivo Android, versión del SDK y pasos mínimos de reproducción.
3. No publiques exploits activos antes de que exista un parche verificado.
