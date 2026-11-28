# Regenorakel

Android-Regenradar-App auf Basis von **Kotlin**, **Jetpack Compose (Material 3)**, **MapLibre Android SDK**, **OpenFreeMap** und dem **DWD GeoServer WMS** (`dwd:Radar_rv_product_1x1km_ger`).

## Features
- Interaktive MapLibre-Karte mit umschaltbarer, kostenfreier Open-Data-Basiskarte (**OpenFreeMap Positron & Liberty**)
- **Standort-Fokus** auf die eigene Handyposition (inkl. optionaler Hintergrund-Standortfreigabe)
- DWD-Niederschlagsradar + 2-Stunden-Nowcast-Prognose in 5-Minuten-Schritten (`-60 Min.` bis `+120 Min.`)
- Flackerfreie Zeit-Animation über vorab angelegte `RasterSource`-/`RasterLayer`-Ebenen (`rasterOpacity`-Wechsel)
- **Regenwarnungen per Benachrichtigung** (WorkManager prüft alle 15 Min. die DWD-Prognose für den Standort auf nahende Regenfelder + manueller Sofort-Check)
- **Animiertes Home-Screen-Widget** mit `+`/`−`-Zoom, Play/Pause, Refresh und OpenFreeMap-Karte (BKG TopPlusOpen als Fallback)
- **Über & Lizenzen**-Dialog mit vollständigen Open-Data- und Open-Source-Quellenangaben

## Build & Release
```bash
# Debug APK
./gradlew assembleDebug

# Signiertes Play-Store App Bundle (.aab) – benötigt lokale keystore.properties
./gradlew bundleRelease
```

## Lizenz
Dieses Projekt steht unter der **Apache License 2.0** (siehe [LICENSE](LICENSE)).

*Datenbasis: Deutscher Wetterdienst (GeoNutzV) • Karte: © OpenFreeMap / © OpenMapTiles / © OpenStreetMap-Mitwirkende • BKG TopPlusOpen (dl-de/by-2-0)*
