# B02N Tongsheng / Virvolt 900 — Application Android BLE

Application Android open-source (Kotlin + Jetpack Compose) permettant de communiquer en Bluetooth Low Energy (BLE) avec un écran **Huiye B02N** (kits vélo électrique **Virvolt 900 / Tongsheng**) : tableau de bord temps réel, historique des trajets, exploration des registres écran et **navigation GPS gratuite projetée directement sur l'écran du vélo**.

> **Projet expérimental** : cette application est indépendante et n'est pas affiliée à Huiye, Tongsheng ou Virvolt. Utilisez-la à vos propres risques, notamment lors de l'écriture sur les registres de l'écran.

---

## Fonctionnalités

- **Appairage rapide multi-vélos** :
  - Scan du **QR code** affiché par l'écran du vélo (via Google Play Services Code Scanner) pour extraire automatiquement l'adresse MAC.
  - Scanner **BLE** détectant les écrans `VIRVOLT` / service Nordic UART (`NUS`).
  - Mémorisation de la dernière adresse MAC et **reconnexion automatique**.
- **Tableau de bord temps réel (protocole BFIOT)** :
  - Authentification AES-128-ECB + keepalive horloge Unix (offset 62).
  - Vitesse instantanée BLE (`km/h`), niveau d'assistance **PAS** (`x/5`), batterie (`%`), état du **phare**, **ODO** et **TRIP**.
- **Navigation GPS gratuite projetée sur l'écran B02N** :
  - **Carte interactive CyclOSM / OpenStreetMap** (`osmdroid`) affichant directement les pistes cyclables et voies vertes (zoom, déplacement, recentrage GPS, destination par appui long sur la carte).
  - Recherche d'adresse gratuite via **OpenStreetMap Nominatim**.
  - Calcul d'itinéraire vélo **sécurisé** via **Valhalla OSM** (profil *Sécurisé* privilégiant pistes cyclables, voies vertes et rues calmes, avec choix *Équilibré* / *Direct* et fallback **OSRM Cycling**).
  - **Recalcul automatique d'itinéraire** en cas de sortie de route (> 45 m), avec mise à jour immédiate sur la carte et sur l'écran B02N (`DST=0xF1`, `CMD=0x03`).
  - **Destinations favorites (labels personnalisés : Home, Work, etc.) et historique récent** sauvegardés localement en base Room, accessibles en 1 clic.
- **Enregistrement et historique des trajets (Room)** :
  - Sauvegarde locale de la durée, distance, vitesse moyenne/max et delta ODO brut.
- **Outils avancés (onglet Réglages)** :
  - Lecture / écriture sécurisée sur la table écran `0x10` (jamais de lecture hors `0x10`).
  - Test de commande phare (offset configurable) et calibration des coefficients ODO/Trip.
  - **Inspecteur télémétrie** dédié affichant les blocs `id=1` / `id=9` avec surbrillance en direct des octets modifiés.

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
   > `local.properties` est listé dans `.gitignore` et ne sera jamais versionné. En CI ou en ligne de commande, la clé peut aussi être passée via la variable d'environnement `BFIOT_AES_KEY`.

---

## Compiler et installer

### Via Android Studio
1. Ouvrir le dossier du projet dans Android Studio.
2. Laisser Gradle synchroniser le projet.
3. Brancher votre téléphone en USB avec le **Débogage USB** activé, puis cliquer sur **Run (`app`)**.

### En ligne de commande
```bash
# Compiler l'APK debug
./gradlew :app:assembleDebug

# Lancer les tests unitaires (protocole BFIOT, télémétrie, projection B02N, parseur QR)
./gradlew :app:testDebugUnitTest

# Installer directement sur un téléphone connecté en ADB
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

L'APK généré se trouve dans : `app/build/outputs/apk/debug/app-debug.apk`.

---

## Mise en route sur le vélo

1. **Allumer l'écran B02N** du vélo et activer le **Bluetooth** (ainsi que la **Localisation** pour la carte GPS) sur le téléphone.
2. Ouvrir l'application et accorder les permissions Bluetooth et Localisation demandées.
3. Pour la première connexion :
   - Cliquer sur **Scanner QR** sur l'écran d'accueil et viser le QR code du vélo — l'adresse MAC est extraite, mémorisée et la connexion démarre immédiatement.
   - Ou cliquer sur l'icône loupe (**Scanner BLE**) pour détecter le vélo à proximité et le sélectionner.
4. Une fois l'état passé à **CONNECTÉ** :
   - L'onglet **Tableau** affiche la vitesse, le PAS, la batterie, le phare, l'ODO, le Trip et permet d'enregistrer un trajet.
   - L'onglet **Carte** permet de taper une adresse, calculer un itinéraire vélo et cliquer sur **Projeter sur l'écran B02N** (ou **Tester flèche sur B02N** pour vérifier l'affichage à l'arrêt).
   - L'onglet **Trajets** consulte l'historique sauvegardé localement.
   - L'onglet **Réglages** donne accès à l'**Inspecteur télémétrie**, à la lecture/écriture de la table `0x10` et à la calibration ODO/Trip.

---

## Architecture du projet

```text
app/src/main/java/com/example/virvolt/
├── VirvoltApplication.kt           # Initialisation clé AES (BuildConfig), Room, BLE & GPS
├── ble/
│   ├── VirvoltClient.kt            # Client BLE GATT, auth AES-128, keepalive, R/W 0x10, nav 0xF1
│   ├── BleScanner.kt               # Découverte BLE des écrans VIRVOLT / NUS
│   ├── BikeQrParser.kt             # Extraction de la MAC depuis un QR code
│   ├── TelemetryDecoder.kt         # Décodage blocs id=1 / id=9 + diff octets temps réel
│   ├── DisplayRegisters.kt         # Schéma & lecture de la table écran 0x10
│   └── B02nNavigationProtocol.kt   # Encodage trames projection navigation (DST=0xF1, CMD=0x03)
├── data/local/
│   ├── DevicePreferences.kt        # Préférences vélo (MAC, reconnexion, calibration)
│   └── TripDatabase.kt             # Base Room (TripEntity, TripDao, VirvoltDatabase)
├── navigation/
│   ├── GpsLocationTracker.kt       # Suivi GPS natif (LocationManager)
│   └── RoutingService.kt           # Géocodage OSM Nominatim + itinéraire vélo OSRM
├── ui/
│   ├── MainActivity.kt             # Permissions runtime + Google QR Code Scanner
│   ├── navigation/AppNavigation.kt # Navigation Compose (4 onglets + Scanner + Inspecteur)
│   └── screens/                    # Dashboard, Scan, Map, Trips, Settings, TelemetryInspector
└── utils/
    ├── VirvoltViewModel.kt         # État global (StateFlow) BLE, télémétrie, trajets, navigation
    └── VirvoltViewModelFactory.kt
```


---

## Licence

Ce projet est distribué sous licence **MIT** — voir le fichier [LICENSE](LICENSE) pour plus de détails.

