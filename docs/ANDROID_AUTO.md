# Android Auto : installation et test

Redline se déclare **application de navigation** (`androidx.car.app.category.NAVIGATION`) :
c'est la seule catégorie qui donne accès à la surface de dessin libre. Conséquences :

- l'app n'est pas publiable sur le Play Store en l'état (ce n'est pas un GPS) : sideload uniquement ;
- Android Auto n'affiche qu'une app de navigation à la fois : pendant que Redline est au
  premier plan, Maps/Waze passent en arrière-plan (le guidage vocal continue en général).

## 1. Activer le mode développeur d'Android Auto et les sources inconnues

Sans cette option, Android Auto **masque les apps qui ne viennent pas du Play Store**.

1. Ouvrir les réglages d'Android Auto sur le téléphone :
   *Paramètres → Appareils connectés → Préférences de connexion → Android Auto*
   (ou rechercher « Android Auto » dans les paramètres).
2. Faire défiler jusqu'en bas et **toucher 10 fois « Version »** ; accepter l'avertissement.
3. Menu **⋮** (en haut à droite) → **Paramètres pour les développeurs**.
4. Cocher **« Sources inconnues »** (*Unknown sources*).
5. Optionnel, dans le menu de lancement d'Android Auto (*Personnaliser le lanceur*) :
   vérifier que **Redline** est coché.

À refaire si Android Auto est réinitialisé ou si ses données sont effacées.

## 2. Installer l'APK

```bash
./gradlew :app:installDebug
```

ou, avec un APK déjà construit :

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

La version **debug** accepte tout hôte Android Auto (DHU compris). La version **release**
n'accepte que les hôtes Android Auto signés par Google (liste fournie par la Car App Library).

## 3. Tester sur le Desktop Head Unit (DHU), sans voiture

Le DHU est un « autoradio » Android Auto qui tourne sur l'ordinateur et se connecte au
téléphone par USB (adb).

1. Installer le DHU : Android Studio → *SDK Manager → SDK Tools → Android Auto Desktop Head Unit Emulator*,
   ou en ligne de commande :
   ```bash
   sdkmanager "extras;google;auto"
   ```
2. Sur le téléphone, dans Android Auto (menu **⋮** une fois le mode développeur actif) :
   **« Démarrer le serveur de l'unité principale »** (*Start head unit server*).
3. Téléphone branché en USB avec le débogage activé, rediriger le port :
   ```bash
   adb forward tcp:5277 tcp:5277
   ```
4. Lancer le DHU :
   ```bash
   cd "$ANDROID_HOME/extras/google/auto"
   ./desktop-head-unit
   ```
   Sous Windows : `desktop-head-unit.exe`. Sous Linux, il peut falloir installer `libc++1`.
5. Dans le DHU, ouvrir le lanceur et choisir **Redline**. Sans dongle, l'app démarre en
   **mode simulation** (indicateur `SIM` en haut à gauche).

### Plusieurs résolutions

Les fichiers de `config/` couvrent les cas à vérifier :

| Fichier | Écran simulé |
|---|---|
| `default.ini` | 800×480 (autoradio d'entrée de gamme) |
| `default_6in.ini` | 800×480 avec marges |
| `default_720p.ini` | 1280×720 |
| `default_wide.ini` | 1280×720 dont 220 px de marge : zone utile très large |
| `default_1080p.ini` | 1920×1080 |

```bash
./desktop-head-unit -c config/default_wide.ini
```

### Commandes utiles dans la console du DHU

| Commande | Effet |
|---|---|
| `day` / `night` | Force le mode jour / nuit (le tableau de bord change de thème) |
| `daynight` | Bascule jour/nuit |
| `screenshot <fichier.png>` | Capture de l'écran du DHU |
| `help` | Liste des commandes |

## 4. Dans la voiture

1. Brancher le téléphone (ou Android Auto sans fil si la Talisman et le téléphone le permettent).
2. Ouvrir Redline depuis le lanceur Android Auto.
3. Le choix simulation / dongle se fait sur le téléphone (toucher le tableau de bord →
   *Connexion au dongle…*) ; il est mémorisé et s'applique aussi à Android Auto.

## 5. Connexion au dongle (iCar Pro 2S)

- **Bluetooth Classic** : appairer le dongle dans les réglages Bluetooth du téléphone
  (code 1234 ou 0000), puis le choisir dans la liste « Appareils appairés ».
- **BLE** : pas d'appairage ; contact mis, lancer « Rechercher » et toucher le dongle.
  Le service GATT et les caractéristiques sont détectés automatiquement ; le profil retenu
  est écrit dans le journal de l'écran Connexion.
- Permissions demandées : *Appareils à proximité* (Bluetooth) et notifications.
- Une notification « Redline · connecté » indique que la connexion est maintenue écran
  éteint (service au premier plan). Elle s'arrête une minute après la fermeture du dernier
  écran, ou via son bouton « Arrêter ».
- Dongle endormi, Bluetooth coupé, contact coupé : l'app réessaie seule (1 s → 30 s) et
  l'indicateur en haut à gauche du tableau de bord affiche la raison.

## Ce que fait l'app côté Android Auto

- `DashCarAppService` → `DashSession` → `DashScreen` (`NavigationTemplate`).
- La `SurfaceCallback` reçoit la surface et les zones :
  - `onVisibleAreaChanged` : zone non masquée par l'hôte ;
  - `onStableAreaChanged` : zone qui ne sera jamais masquée, même quand l'hôte affiche
    ses éléments. **Tout le contenu (jauges, valeurs, indicateur) est placé dans la zone
    stable** ; si l'hôte n'en fournit pas, la zone visible sert de repli.
- La mise en page s'adapte au rapport largeur/hauteur de cette zone (large, paysage, portrait) :
  voir `docs/screenshots/`.
- Thème jour/nuit selon `CarContext.isDarkMode` (suit les phares / le capteur de la voiture).
- La barre d'actions, obligatoire avec `NavigationTemplate`, contient un seul bouton :
  **« Pics ↺ »**, qui remet les repères de pic à zéro.
- Le téléphone et la voiture partagent le même moteur de télémétrie (une seule connexion au
  dongle) ; il s'arrête quand plus aucun écran ne l'utilise.
