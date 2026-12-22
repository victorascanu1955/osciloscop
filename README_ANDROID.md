# Osciloscop OTG pentru Android (Arduino Leonardo / Raspberry Pi Pico)

Aplicație Android nativă (Kotlin) pentru telefon sau tabletă cu **USB-OTG**, compatibilă 100% cu firmware-ul [osciloscop_leonardo_mmc4066.ino](../osciloscop_leonardo_mmc4066.ino) și cu etajul bipolar (`DC: ±5 V`, `AC: ±2.5 V` pe `1x`).

## Funcționalități
- Conectare automată prin **USB-OTG** (`115200 baud`, cu `DTR = true` și `RTS = true` pentru Arduino Leonardo).
- Decodare pachete binare `0xAA 0x55` (`518 bytes`, `CH1` + `CH2` pe 8 biți).
- Comutare `DC / AC` (`'0'..'3'`), sondă `1x / 10x`, `V/div`, bază de timp (`'A'..'F'`), `Trigger` (`CH1/CH2`, `Rising/Falling`), `RUN / STOP` și **Mod Demo**.

## Cum obții fișierul `.apk`

### Varianta 1 — Fără să instalezi nimic pe PC (GitHub Actions)
1. Creează un repository pe GitHub și urcă conținutul folderului `android_osciloscop/` (inclusiv `.github/workflows/build-apk.yml`).
2. Intră în tab-ul **Actions** din GitHub $\rightarrow$ rulează / așteaptă să se termine workflow-ul **Build Android APK** (~2 minute).
3. Descarcă arhiva **`OsciloscopOTG-debug-apk`** $\rightarrow$ extrage **`app-debug.apk`** și instalează-l pe telefon.

### Varianta 2 — Local pe PC (Android Studio)
1. Instalează **Android Studio** și deschide folderul `android_osciloscop/`.
2. Așteaptă sincronizarea Gradle, apoi alege **Build $\rightarrow$ Build Bundle(s) / APK(s) $\rightarrow$ Build APK(s)** (sau apasă **Run** cu telefonul conectat prin USB cu *USB Debugging*).
