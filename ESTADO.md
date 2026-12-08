# ESTADO - Music Drop (`v2.4.6` / `versionCode 50`)

## 1. Stack y reglas fijas
- **Lenguaje y UI**: Kotlin (JVM 17), Jetpack Compose + Material 3, targetSdk 35.
- **Librerías clave**: `NewPipeExtractor v0.27.1`, `lame 1.0.1032` (MP3), `smbj 0.13.0` (SMB/NAS), `coil-compose 2.6.0`, `junit 4.13.2`.
- **Reglas fijas**: `usesCleartextTraffic=false`, `allowBackup=false`, sanitización `..` en rutas locales/SMB, `MusicDrop.apk` en la raíz NO se sube a Git (solo Releases).
- **GitHub y Releases**: no subir `.agent/rules/` (ignorado en `.gitignore`), incrementar `versionCode`/`versionName` en `app/build.gradle.kts`, verificar `gradlew.bat testDebugUnitTest assembleDebug`, compilar `gradlew.bat assembleRelease` y copiar el APK resultante como `MusicDrop.apk` en la raíz del proyecto, hacer commit/push a `main` y entregar el *What's New* combinado (EN + ES en un único bloque) para la Release.

## 2. Qué funciona ya
- **Descarga y cola**: extracción YouTube, conversión/normalización LUFS, ID3v2.3 + carátula + letra, escritura atómica de cola y reintento automático al recuperar Wi-Fi/Ethernet.
- **Destino dual**: guardado en almacenamiento local (`Music/` + MediaStore) o NAS vía SMB (Local/Tailscale).
- **Búsqueda y captura**: buscador YouTube, enlaces compartidos (`ACTION_SEND`), portapapeles inteligente, Deep Links (`musicdrop://search|download|paste`) y App Shortcuts.
- **Historial y edición**: listado con reproducción previa, reencolado y edición completa en cada ficha mediante chips de Letra (`LyricsEditorDialog`), Editar (`EditMetadataDialog`) y Versiones (`CandidateSelectorDialog`) igual que en la cola de descarga (actualiza historial, archivo ID3v2.3/carpeta y cola completada).
- **Ajustes y guía**: temas, configuración NAS/local, auto-updater GitHub, enlace Ko-fi y Guía de Usuario (secciones 1-6).

## 3. Archivos clave
- `app/build.gradle.kts` — versión, firma release y dependencias.
- `app/src/main/AndroidManifest.xml` — permisos, `ACTION_SEND`, Deep Links `musicdrop://` y `shortcuts.xml`.
- `app/src/main/kotlin/com/nasmusicdrop/app/MainActivity.kt` — navegación por pestañas, intents entrantes, portapapeles y mini-reproductor.
- `app/src/main/kotlin/com/nasmusicdrop/app/ui/main/MainViewModel.kt` — estado global, búsquedas y re-etiquetado/movimiento desde historial.
- `app/src/main/kotlin/com/nasmusicdrop/app/ui/main/HistoryScreen.kt` — historial, fichas con chips de edición y diálogo de detalles.
- `app/src/main/kotlin/com/nasmusicdrop/app/ui/main/dialogs/MainDialogs.kt` — diálogos compartidos (`MetadataActionChips`, `LyricsEditorDialog`, `EditMetadataDialog`, `CandidateSelectorDialog`).
- `app/src/main/kotlin/com/nasmusicdrop/app/ui/main/SettingsScreen.kt` — ajustes, enlace Ko-fi y `UserGuideDialog`.
- `app/src/main/kotlin/com/nasmusicdrop/app/data/queue/DownloadQueueManager.kt` — cola persistente, procesado MP3 y auto-retry por red.
- `app/src/main/kotlin/com/nasmusicdrop/app/data/nas/SmbNasService.kt` y `.../local/LocalStorageService.kt` — lectura, subida, borrado y sanitización de rutas.

## 4. Pendientes para el próximo lote
- Publicar Release `v2.4.6` cuando se compile la siguiente versión con la guía actualizada y edición mejorada.
- Valorar acciones rápidas en notificación de descarga (cancelar/reintentar) si se necesita en el futuro.
