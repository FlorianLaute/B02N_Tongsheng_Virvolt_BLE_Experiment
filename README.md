# B02N Tongsheng / Virvolt 900 — Application Android BLE

Application Android open-source (Kotlin + Jetpack Compose) permettant de communiquer en Bluetooth Low Energy (BLE) avec un écran **Huiye B02N** (kits vélo électrique **Virvolt 900 / Tongsheng**) : tableau de bord temps réel, diagnostic moteur, profils multi-vélos, enregistrement automatique des trajets, **navigation GPS vélo sécurisée projetée directement sur l'écran du vélo** et guidage vocal en français.

> **Projet expérimental** : cette application est indépendante et n'est pas affiliée à Huiye, Tongsheng ou Virvolt. Utilisez-la à vos propres risques, notamment lors de l'écriture sur les registres de l'écran.

---

## Fonctionnalités

### Connexion BLE, multi-vélos & diagnostic VAE
- **Appairage rapide** :
  - Scan du **QR code** affiché par l'écran du vélo (Google Play Services Code Scanner) pour extraire automatiquement l'adresse MAC.
  - Scanner **BLE** détectant les écrans `VIRVOLT` / service Nordic UART (`NUS`).
  - **Reconnexion automatique** et **profils multi-vélos** (nom personnalisé, MAC, taille de roue, calibration ODO/Trip, offset phare et statistiques de trajets séparées par vélo).
- **Tableau de bord temps réel (protocole BFIOT)** :
  - Authentification AES-128-ECB + keepalive horloge Unix (offset 62).
  - Vitesse instantanée BLE (`km/h`), niveau d'assistance **PAS** (`x/5`), batterie (`%`), **autonomie restante estimée (`km`)**, état du **phare**, **ODO** et **TRIP**.
  - **Décodage des codes d'erreur moteur / contrôleur** Tongsheng & B02N avec alerte en français et conseil de dépannage.
  - **Mode paysage / support guidon** : affichage cockpit 2 colonnes sans défilement sur le tableau de bord et la carte.

### Mode conduite (téléphone dans la poche)
- **Foreground Service (`location|connectedDevice`) + notification persistante** : maintient le GPS, le trajet et les flèches sur l'écran B02N même écran éteint.
- **Démarrage & pause automatique des trajets** : démarre dès que le vélo roule (`≥ 2,5 km/h`), met en pause automatiquement aux feux rouges (`< 1,2 km/h`) et exclut les arrêts du calcul de vitesse moyenne.
- **Guidage vocal en français (Text-to-Speech)** : annonce chaque virage sur 3 paliers (~250 m, ~80 m, « Maintenant… »), les recalculs hors-route et l'arrivée, avec atténuation temporaire (*audio ducking*) de la musique en cours.

### Navigation vélo sécurisée, GPX & autonomie
- **Carte interactive CyclOSM / OpenStreetMap** (`osmdroid`) mettant en valeur les pistes cyclables et voies vertes :
  - Bascule **CyclOSM / OSM Standard** et orientation **Nord ↑ / Cap GPS ↑**.
  - **Cache hors-ligne (`CacheManager`)** pour pré-télécharger les tuiles autour d'un itinéraire ou d'une zone.
- **Calcul d'itinéraire vélo sécurisé** :
  - Recherche d'adresse gratuite via **OpenStreetMap Nominatim**.
  - Routage vélo via **Valhalla OSM** (profil *Sécurisé* privilégiant pistes cyclables et voies vertes, choix *Équilibré* / *Direct*, fallback **OSRM Cycling**), **étapes intermédiaires (waypoints)** et **recalcul automatique hors-route**.
  - **Dénivelé (`D+` / `D-`)** via Valhalla `/height` + **vérification d'autonomie batterie** avant le départ (*OK / Juste / Insuffisante*).
  - **Projection turn-by-turn sur l'écran B02N** (`DST=0xF1`, `CMD=0x03`).
- **Favoris (labels personnalisés : Home, Work…), historique récent & Import/Export GPX 1.1** :
  - Import d'une trace `.gpx` (Komoot, Strava, EuroVelo…) avec synthèse automatique des virages pour le B02N.
  - Export `.gpx` de tes trajets enregistrés et de tes itinéraires calculés.

### Historique enrichi, sauvegarde & outils avancés
- **Écran Détail du trajet** : tracé complet sur carte CyclOSM, courbes **Vitesse / PAS / Batterie / Altitude**, répartition du temps par niveau **PAS (0–5)** et bouton *Refaire ce parcours*.
- **Sauvegarde & restauration locale JSON** : exporte/importe tes profils vélos, favoris, historique et trajets lors d'un changement de téléphone.
- **Outils avancés (Réglages)** : lecture/écriture table écran `0x10`, test phare, calibration ODO/Trip et **Inspecteur télémétrie** (blocs `id=1`/`id=9` + consultation des codes d'erreur).

---

## Prérequis

- **Android Studio** (Giraffe / Iguana / Jellyfish ou plus récent) ou **JDK 17** en ligne de commande.
- **Android SDK 34** (`compileSdk = 34`, `minSdk = 26` / Android 8.0+).
- Un téléphone Android physique avec Bluetooth Low Energy (recommandé : Google Play Services pour le scanner QR).
- La **clé AES-128 BFIOT** (16 octets) correspondant au protocole de votre écran B02N (non incluse dans ce dépôt public).

---

## Configuration avant compilation

1. Cloner le dépôt :
   ```bash
   git clone https://github.com/FlorianLaute/B02N_Tongsheng_Virvolt_BLE_Experiment.git
   cd B02N_Tongsheng_Virvolt_BLE_Experiment
   ```

2. Créer le fichier `local.properties` à la racine du projet à partir de l'exemple fourni :
   ```bash
   cp local.properties.example local.properties
   ```

3. Renseigner dans `local.properties` le chemin du SDK Android et votre clé AES-128 (`bfiot.aesKey` accepte 16 caractères ASCII ou 32 caractères hexadécimaux) :
   ```properties
   sdk.dir=/chemin/vers/Android/Sdk
   bfiot.aesKey=VOTRE_CLE_16_CARACTERES
   ```
   > `local.properties` et `keystore.properties` sont listés dans `.gitignore` et ne sont jamais versionnés. En CI ou en ligne de commande, la clé peut aussi être passée via la variable d'environnement `BFIOT_AES_KEY`.

---

## Compiler, tester et publier

### En ligne de commande (JDK 17 requis)
```bash
# Lancer les tests unitaires
./gradlew :app:testDebugUnitTest

# Compiler l'APK debug
./gradlew :app:assembleDebug

# Compiler l'APK release (minifié R8 et signé si keystore.properties est présent)
./gradlew :app:assembleRelease

# Installer directement sur un téléphone connecté en ADB
adb install -r app/build/outputs/apk/release/app-release.apk
```

### Intégration continue (GitHub Actions)
Le workflow [.github/workflows/android-ci.yml](.github/workflows/android-ci.yml) exécute automatiquement les tests unitaires et compile l'APK à chaque push/PR sur `main`, et crée une **GitHub Release** avec l'APK release lors d'un tag `v*` (ex. `git tag v1.0.0 && git push origin v1.0.0`).
Secrets GitHub optionnels : `BFIOT_AES_KEY`, `RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`.

---

## Architecture du projet

```text
app/src/main/java/com/example/virvolt/
├── VirvoltApplication.kt             # Config osmdroid (User-Agent OSM), clé AES, Room, BLE & GPS
├── ble/
│   ├── VirvoltClient.kt              # Client BLE GATT, auth AES-128, keepalive, R/W 0x10, nav 0xF1
│   ├── BleScanner.kt                 # Découverte BLE des écrans VIRVOLT / NUS
│   ├── BikeQrParser.kt               # Extraction de la MAC depuis un QR code
│   ├── TelemetryDecoder.kt           # Décodage blocs id=1 / id=9 + diff octets temps réel
│   ├── B02nFaultDecoder.kt           # Décodage en français des codes d'erreur Tongsheng / B02N
│   ├── DisplayRegisters.kt           # Schéma & lecture de la table écran 0x10
│   └── B02nNavigationProtocol.kt     # Encodage trames projection navigation (DST=0xF1, CMD=0x03)
├── data/local/
│   ├── DevicePreferences.kt          # Préférences vélo, auto-trajet, auto-pause et guidage vocal
│   ├── TripDatabase.kt               # Base Room v4 (TripEntity, SavedDestinationEntity, BikeProfileEntity)
│   └── BackupCodec.kt                # Sauvegarde / restauration complète au format JSON
├── navigation/
│   ├── GpsLocationTracker.kt         # Suivi GPS natif (position, vitesse, cap, altitude)
│   ├── RoutingService.kt             # Nominatim + Valhalla vélo sécurisé (waypoints, D+/D-) + fallback OSRM
│   ├── GpxCodec.kt                   # Import / Export GPX 1.1 + synthèse virages B02N
│   ├── BatteryRangeEstimator.kt      # Estimation autonomie km & faisabilité batterie d'un parcours
│   ├── TripAutoControl.kt            # Automate démarrage auto et pause auto aux feux rouges
│   ├── TripMetricsCodec.kt           # Échantillons vitesse / PAS / batterie / altitude & stats PAS
│   ├── VoiceGuidancePlanner.kt       # Planificateur d'annonces vocales en français (3 paliers)
│   └── VoiceGuidanceManager.kt       # Wrapper Android TextToSpeech avec audio ducking
├── service/
│   └── RideForegroundService.kt      # Foreground Service Android 14+ (location|connectedDevice)
├── ui/
│   ├── MainActivity.kt               # Permissions runtime (BLE, GPS, Notifications) & Scanner QR
│   ├── navigation/AppNavigation.kt   # Navigation Compose (4 onglets + Scanner + Détail Trajet + Inspecteur)
│   └── screens/                      # Dashboard, Map, Trips, TripDetail, Settings, Scan, TelemetryInspector
└── utils/
    ├── VirvoltViewModel.kt           # État global (StateFlow) BLE, trajets, profils, navigation, backup
    └── VirvoltViewModelFactory.kt
```

---

## Licence

Ce projet est distribué sous licence **MIT** — voir le fichier [LICENSE](LICENSE) pour plus de détails.
