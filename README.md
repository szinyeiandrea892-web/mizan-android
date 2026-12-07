# Mizan Stock — Android

## Build the APK
- GitHub: push this folder to a repository → tab "Actions" → "Build APK" → download "MizanStock-apk".
- Android Studio: open the folder → Build → Build APK(s) (release).
- Command line: `gradle :app:assembleRelease` (JDK 17 + Android SDK 34).

The signing key is NOT in this repository. The build gets it from two repository secrets
(Settings → Secrets and variables → Actions): `MZ_KEYSTORE_B64` (keystore file in base64) and `MZ_KEYSTORE_PASS`.
Keep the keystore file safe: every update must be signed with the same key, otherwise Android refuses to install it over the old version.

## Several phones with the same data
First launch asks how the phone is used:
- "Un seul téléphone": data on this phone.
- "Téléphone principal": data on this phone; other phones connect to it over Wi-Fi (port 8787, discovery UDP 8788).
- "Téléphone secondaire": finds the main phone ("Rechercher"), enter its 6-digit code (shown in Paramètres → Téléphones (réseau)).
Data: files/mizan.db (+ mizan.db.prev), daily backups in files/backups and Documents/MizanStock.
