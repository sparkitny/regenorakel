# Datenschutzerklärung – Regenorakel

**Stand:** November 2026

## 1. Überblick
Regenorakel ist eine kostenlose, werbefreie Regenradar-App für Android. Der Schutz deiner Privatsphäre steht an erster Stelle: Die App betreibt **keine eigenen Server**, verwendet **kein Tracking**, **keine Analyse-Dienste** und **keine Werbung**.

## 2. Standortdaten
- Wenn du die Standortberechtigung erteilst, nutzt Regenorakel deinen Gerätestandort ausschließlich lokal auf deinem Gerät, um:
  1. die Regenradar-Karte auf deinen Standort zu zentrieren,
  2. das Home-Screen-Widget auf deinen Standort auszurichten und
  3. (optional, nur wenn aktiviert) im Hintergrund zu prüfen, ob sich ein Regenfeld deinem Standort nähert, um dir eine Benachrichtigung anzuzeigen.
- Deine Koordinaten werden lediglich lokal in den App-Einstellungen (`SharedPreferences`) gespeichert und niemals an Server des Entwicklers übertragen.

## 3. Externe Kartendienste & Wetterdaten
Zum Laden der Karten- und Wetterdaten stellt die App direkte HTTPS-Anfragen an folgende öffentliche Open-Data-Dienste:
- **Deutscher Wetterdienst (DWD):** `maps.dwd.de` (Niederschlagsradar-Kacheln & 2-Stunden-Prognose)
- **OpenFreeMap:** `tiles.openfreemap.org` (Vektor-Basiskarte auf Basis von OpenStreetMap)
- **Bundesamt für Kartographie und Geodäsie (BKG):** `sgx.geodatenzentrum.de` (Fallback-Basiskarte für das Widget)

Dabei werden technisch bedingt deine IP-Adresse sowie der angefragte Kartenausschnitt (Koordinaten-Bounding-Box) an den jeweiligen Dienst übermittelt. Es werden keine personenbezogenen Nutzerkonten oder Geräte-IDs übertragen.

## 4. Berechtigungen
- **Internet (`INTERNET`):** Zum Abrufen der Radar- und Kartendaten.
- **Standort (`ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION`):** Optional, zur Kartenzentrierung auf deine Position.
- **Hintergrund-Standort (`ACCESS_BACKGROUND_LOCATION`):** Optional, nur wenn du automatische Regenwarnungen oder Widget-Updates bei wechselndem Standort im Hintergrund nutzen möchtest.
- **Benachrichtigungen (`POST_NOTIFICATIONS`):** Optional, für Warnungen bei nahenden Regenfeldern.

## 5. Kontakt
Verantwortlich für diese App:  
Sebastian Parkitny  
E-Mail: sebastian.parkitny.development@gmail.com
