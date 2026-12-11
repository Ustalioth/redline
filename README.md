# Redline

Tableau de bord **Android Auto** pour Renault Talisman 2.0 Blue dCi : puissance et couple en
temps réel, températures d'eau et d'huile, tension batterie, lus par un dongle **ELM327
Bluetooth** (Vgate iCar Pro 2S) sur la prise OBD-II.

Application personnelle, installée hors Play Store (sideload). **Lecture seule** : elle ne peut
rien écrire, effacer ni reprogrammer dans les calculateurs.

![Android Auto, 800×480, style Sport](docs/screenshots/sport_car_800x480_night.png)

| Écran large | Moteur froid | Téléphone |
|---|---|---|
| ![](docs/screenshots/sport_car_1920x720_night.png) | ![](docs/screenshots/sport_car_1280x720_cold.png) | ![](docs/screenshots/sport_phone_1080x2400_portrait.png) |

Deux styles au choix dans les Réglages : **Sport** (par défaut : cadrans à aiguille, lunette
métallique, zone rouge, chiffres italiques) et **Néon** (arcs lumineux cyan → rouge,
[aperçu](docs/screenshots/neon_car_800x480_night.png)).

Icône : ![icône](docs/screenshots/icon.png)

## Sommaire

1. [Fonctionnalités](#fonctionnalités)
2. [Sécurité : lecture seule](#sécurité--lecture-seule)
3. [Construire l'application](#construire-lapplication)
4. [Installer sur le téléphone (sideload)](#installer-sur-le-téléphone-sideload)
5. [Activer Android Auto en mode développeur](#activer-android-auto-en-mode-développeur)
6. [Tester sans voiture : Desktop Head Unit](#tester-sans-voiture--desktop-head-unit-dhu)
7. [Première connexion au dongle](#première-connexion-au-dongle)
8. [Utilisation](#utilisation)
9. [Compléter le fichier de config (DID Renault)](#compléter-le-fichier-de-config-did-renault)
10. [Architecture](#architecture)
11. [Dépannage](#dépannage)
12. [Licences](#licences)

## Fonctionnalités

- **Jauges principales** : puissance (ch, avec kW) et couple (Nm), cadran 270° avec aiguille,
  zone rouge en fin d'échelle et traînée lumineuse dont la couleur suit la charge (argent →
  ambre → rouge), valeur numérique au centre, repère de pic qui retombe doucement après 3 s.
  Animation à 60 fps entre des échantillons à 5–20 Hz.
- **Puissance calculée** : `P(kW) = C(Nm) × tr/min × 2π / 60 / 1000`, `ch = kW × 1,3596`.
  Le régime sert au calcul mais n'est pas affiché ; le couple négatif (frein moteur) est affiché à 0.
- **Infos secondaires** : eau, huile, batterie, avec zones de couleur configurables
  (froid bleu, normal vert, chaud orange, alerte rouge ; batterie en charge verte, etc.).
- **Indicateur de connexion** discret : source (`SIM`/`OBD`), état, débit réel en Hz.
- **Android Auto** (app de navigation dessinant sur la surface) et **écran téléphone** avec le
  même moteur de rendu ; mise en page adaptée à la zone stable (800×480, 1280×720, très large,
  téléphone portrait/paysage) ; thème jour/nuit.
- **Bluetooth Classic (SPP) et BLE** derrière la même interface, reconnexion automatique
  (dongle endormi, contact coupé, Bluetooth coupé : l'app ne plante jamais).
- **Polling par priorité** : couple et régime en continu (requête multi-PID), températures
  toutes les 3 s, batterie toutes les 2 s, couple de référence lu une fois.
- **Sources de données dans un fichier JSON** (PID standard, `ATRV`, UDS `22` Renault, valeurs
  calculées), avec repli automatique d'une source à l'autre.
- **Console debug** : requêtes brutes filtrées, lecture d'un DID UDS, test de formule.
- **Mode simulation** réaliste (200 ch / 400 Nm, cycle de conduite, montée en température).

## Sécurité : lecture seule

La protection est au plus bas niveau : une connexion Bluetooth n'accepte qu'un objet
`GuardedCommand`, que **seul** `CommandGuard` peut créer
([`CommandGuard.kt`](obd/transport/src/main/kotlin/dev/redline/obd/transport/CommandGuard.kt)).
La console debug passe par le même chemin. C'est une **liste blanche** :

| Autorisé | |
|---|---|
| `01 pid…` | données courantes (1 à 6 PID) |
| `09 pid` | infos véhicule (VIN) |
| `22 did…` | UDS ReadDataByIdentifier (1 à 3 DID) |
| `10 01` | retour en session par défaut uniquement |
| `AT…` | liste fermée de réglages de l'interface ELM (`ATZ`, `ATE0`, `ATSH`, `ATSP`, `ATRV`…) |

Tout le reste est refusé avant d'atteindre le Bluetooth, notamment : `04` (effacement des
défauts), `14`, `2E` (écriture), `31` (routines), `11` (reset), `27` (accès sécurité),
`10 02/03…`, `2F`, `3E`, `34–37`… ainsi que :

- `ATCAF0` : sans formatage automatique, `01 11` deviendrait un `11 01` (ECUReset) déguisé ;
- `ATFCSD` hors trame de contrôle de flux `30 xx xx` (permettrait de forger une trame) ;
- `ATWM`/`ATSW` (messages émis périodiquement sur le bus), `ATPP` (EEPROM du dongle), `ATMA`… ;
- une ligne vide (l'ELM327 répéterait la dernière commande) et toute commande chaînée (`\r`).

Les tests couvrent les 256 services, les 256 sous-fonctions de `10` et des tentatives de
contournement, et vérifient qu'une commande refusée n'atteint jamais le dongle.

Limites : la protection ne couvre que cette application (une autre app connectée au même
dongle n'est pas filtrée) et ne peut rien contre un défaut du firmware du dongle.

## Construire l'application

Prérequis : **JDK 17 ou plus**, **Android SDK** (plateforme 36, build-tools 36). Android Studio
fournit les deux ; en ligne de commande, renseigner `sdk.dir` dans `local.properties` ou la
variable `ANDROID_HOME`.

```bash
./gradlew assembleDebug
```

L'APK est produit dans `app/build/outputs/apk/debug/app-debug.apk`.

Tests unitaires (parsing ELM, liste blanche, formules, calcul de puissance, polling, rendu,
Android Auto…) :

```bash
./gradlew test
```

Captures d'écran du tableau de bord générées sans appareil (Robolectric, rendu natif), dans
`render/build/screenshots/` :

```bash
./gradlew :render:testDebugUnitTest
```

Version release (signée avec la clé debug tant qu'aucune clé n'est configurée ; pour un usage
perso c'est suffisant) :

```bash
./gradlew assembleRelease
```

La version **debug** accepte n'importe quel hôte Android Auto (indispensable pour le DHU) ; la
version **release** n'accepte que les hôtes Android Auto signés par Google.

## Installer sur le téléphone (sideload)

Téléphone branché en USB avec le **débogage USB** activé (Paramètres → À propos → toucher 7 fois
« Numéro de build », puis Options pour les développeurs → Débogage USB) :

```bash
./gradlew :app:installDebug
```

ou avec un APK déjà construit :

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Sans câble : copier l'APK sur le téléphone, l'ouvrir et autoriser l'installation d'applications
inconnues pour le gestionnaire de fichiers quand Android le demande.

## Activer Android Auto en mode développeur

Indispensable : sans l'option **Sources inconnues**, Android Auto masque les apps qui ne
viennent pas du Play Store.

1. Ouvrir les réglages d'Android Auto : *Paramètres → Appareils connectés → Préférences de
   connexion → Android Auto* (ou chercher « Android Auto » dans les paramètres).
2. Toucher **10 fois « Version »** en bas de la page, accepter l'avertissement.
3. Menu **⋮** → **Paramètres pour les développeurs** → cocher **Sources inconnues**.
4. Si besoin, *Personnaliser le lanceur* : vérifier que **Redline** est coché.

Redline est une app de **navigation** (c'est la seule catégorie qui donne accès à la surface de
dessin) : une seule app de navigation est active à la fois, donc Maps/Waze passent en arrière-plan
quand Redline est affichée.

Détails : [docs/ANDROID_AUTO.md](docs/ANDROID_AUTO.md).

## Tester sans voiture : Desktop Head Unit (DHU)

1. Installer le DHU : Android Studio → *SDK Manager → SDK Tools → Android Auto Desktop Head
   Unit Emulator*, ou :
   ```bash
   sdkmanager "extras;google;auto"
   ```
2. Sur le téléphone, dans Android Auto (menu ⋮, mode développeur actif) : **Démarrer le serveur
   de l'unité principale**.
3. Téléphone en USB :
   ```bash
   adb forward tcp:5277 tcp:5277
   ```
4. Lancer le DHU :
   ```bash
   cd "$ANDROID_HOME/extras/google/auto" && ./desktop-head-unit
   ```
5. Ouvrir **Redline** dans le lanceur du DHU. Sans dongle, l'app tourne en simulation (`SIM`).

Autres résolutions : `./desktop-head-unit -c config/default_wide.ini` (également
`default.ini` 800×480, `default_720p.ini`, `default_1080p.ini`, `default_6in.ini`).
Dans la console du DHU : `night`, `day` et `daynight` changent le thème ; `screenshot fichier.png`
fait une capture.

## Première connexion au dongle

1. **Bluetooth Classic (recommandé pour commencer)** : appairer l'iCar Pro 2S dans les réglages
   Bluetooth du téléphone (code 1234 ou 0000).
2. Ouvrir Redline, **toucher le tableau de bord** → *Connexion au dongle…* → *Autoriser le
   Bluetooth* (appareils à proximité + notifications).
3. Mettre le contact, puis toucher le dongle dans **Appareils appairés**.
   En **BLE**, pas d'appairage : *Rechercher*, puis toucher le dongle trouvé.
4. Le journal de l'écran Connexion montre : version de l'ELM, protocole, **PID supportés par la
   voiture** et la source retenue pour chaque signal. C'est l'information clé pour savoir si le
   couple (`0162`/`0163`) et l'huile (`015C`) sont disponibles en standard ou s'il faut passer
   par les DID Renault.

Le choix (simulation/dongle et appareil) est mémorisé et vaut aussi pour Android Auto. Une
notification « Redline · Connecté » indique que la connexion est maintenue écran éteint ; elle
s'arrête une minute après la fermeture du dernier écran.

## Utilisation

Toucher le tableau de bord sur le téléphone ouvre le menu :

- **Connexion au dongle…** : source des données, choix du dongle, état et journal.
- **Console debug…** : voir ci-dessous.
- **Réglages…** : échelles (220 ch / 450 Nm par défaut), durée du pic, seuils de couleur
  eau/huile/batterie, style (Sport/Néon), thème du téléphone, fichier de config.
- **Remettre les pics à zéro** (aussi disponible dans Android Auto : bouton *Pics ↺*).

### Console debug

- Requête brute (`0105`, `ATRV`, `22F190`…) : réponse décodée, octets nommés `A`, `B`, `C`…,
  codes d'erreur UDS traduits (`NRC 31 requestOutOfRange (DID non supporté)`).
- Une commande interdite est affichée `! REFUSÉ` avec la raison, et rien n'est envoyé.
- **Lecture d'un DID** : en-tête (`7E0`), réponse (`7E8`), DID → `ATSH`, `ATCRA`, `22 DID`
  envoyés d'un bloc, sans que le polling s'intercale ; le polling remet ensuite ses en-têtes.
- **Tester une formule** sur les octets de la dernière réponse.
- Suspendre le polling, afficher son trafic, copier le journal.

## Compléter le fichier de config (DID Renault)

Toutes les sources de données sont dans
[`app/src/main/assets/datasources.json`](app/src/main/assets/datasources.json). Aucun DID
Renault n'est inventé : les sources UDS sont présentes mais désactivées, avec `"TODO"`.

### Format

```json
{
  "version": 1,
  "elm": { "protocol": "6", "fallbackProtocol": "0", "timeoutMs": 500, "multiPid": true },
  "signals": [
    {
      "id": "oil_temp",
      "unit": "°C",
      "pollMs": 3000,
      "sources": [
        { "type": "pid", "pid": "5C", "formula": "A-40" },
        { "type": "uds", "enabled": false, "header": "7E0", "rxHeader": "7E8",
          "did": "TODO", "formula": "TODO" }
      ]
    }
  ]
}
```

| Champ | Rôle |
|---|---|
| `elm.protocol` | protocole forcé (`ATSP6` = CAN 11 bits 500 kbit/s) ; `fallbackProtocol` en cas d'échec (`0` = auto) |
| `elm.ecuHeader` / `ecuRxHeader` | calculateur interrogé directement en mode 01 (`7E0`/`7E8` = moteur) : sur la Talisman, trois calculateurs répondent à la requête générale `7DF` avec des valeurs différentes. Repli automatique sur `7DF` si le moteur ne répond pas |
| `elm.multiPid` | regrouper plusieurs PID mode 01 par requête (désactivé automatiquement si la voiture refuse) |
| `id` | identifiant ; le tableau de bord utilise `rpm`, `torque`, `coolant`, `oil_temp`, `battery` |
| `pollMs` | période souhaitée ; `0` = aussi souvent que possible |
| `once` | lu une seule fois après la connexion (ex. `torque_ref`) |
| `mustVaryWith` | signal qui doit faire bouger celui-ci (`"rpm"` pour le couple) : si la valeur reste figée alors que le régime parcourt plus de 1000 tr/min, la source est abandonnée au profit de la suivante (PID annoncé mais vide, ex. `0163` à 0) |
| `sources` | liste **ordonnée** : la première source activée, supportée et qui répond est utilisée ; après 3 échecs, on passe à la suivante |

Types de source :

| `type` | Champs | Exemple |
|---|---|---|
| `pid` | `pid` (2 hex), `formula` | `{"type":"pid","pid":"05","formula":"A-40"}` |
| `at` | `cmd` (seul `ATRV` est prévu) | `{"type":"at","cmd":"ATRV"}` |
| `uds` | `header` (`ATSH`), `rxHeader` (`ATCRA`, optionnel), `did` (4 hex), `formula` | `{"type":"uds","header":"7E0","rxHeader":"7E8","did":"1234","formula":"A-40"}` |
| `derived` | `formula` utilisant d'autres signaux | `{"type":"derived","formula":"torque_actual_pct/100*torque_ref"}` |

Toutes acceptent `enabled` (défaut `true`) et `comment`.

**Formules** : `A`, `B`, `C`… = octets de données **après** le PID (mode 01) ou le DID (UDS),
non signés. Opérateurs `+ - * /`, parenthèses, fonctions `s8(x)` (octet signé),
`s16(hi, lo)`, `u16(hi, lo)`, `bit(x, n)`, `min`, `max`, `abs`. Dans une source `derived`, on
utilise les `id` des autres signaux.

Le fichier est vérifié au chargement : faute de frappe dans une clé, PID ou DID mal formé,
formule qui lit un octet que le PID ne renvoie pas, dépendance circulaire… Un fichier invalide
est refusé avec la raison.

### Trouver les DID dans DDT4all

1. Dans DDT4all, ouvrir le calculateur **d'injection** de la Talisman (2.0 Blue dCi).
2. Noter ses **adresses CAN** (requête/réponse), souvent `7E0`/`7E8` pour le moteur, mais à
   confirmer : ce sont les valeurs `header` et `rxHeader`.
3. Chercher la donnée voulue (couple réel, température d'huile…) et regarder la **requête**
   associée : `22 XX XX` → `"did": "XXXX"`.
4. Relever la **position** de la donnée dans la réponse et sa **conversion** (échelle, décalage,
   signe). DDT4all numérote en général les octets à partir de l'octet de service `62` : le
   premier octet après `62 XX XX` (« octet 4 ») correspond à `A`, le suivant à `B`, etc.
   Une conversion du type `valeur = brut × 0,1 − 40` sur deux octets devient
   `(A*256+B)*0.1-40` (ou `s16(A,B)*0.1-40` si la valeur est signée).
5. **Vérifier dans la voiture** avec la console : *Lire le DID*, puis *Tester une formule*
   jusqu'à retrouver la valeur affichée par XTool ou DDT4all.
6. Reporter `did`, `formula`, `header`, `rxHeader` dans `datasources.json` et passer
   `"enabled": true`.

Sur la Talisman 2.0 Blue dCi, `0162` est annoncé mais renvoie toujours `7D` (0 %) : les deux
premières sources ci-dessous sont donc désactivées dans le fichier livré, et le couple est
**estimé** par la charge `0104` du calculateur moteur.

Pour le **couple**, le fichier essaie dans l'ordre (sources activées seulement) :

1. `0162 × 0163` (couple réel en % × couple de référence), PID standard ;
2. `0162 × 400 Nm` si la voiture donne `0162` mais pas `0163` ;
3. la source UDS Renault (désactivée tant que le DID n'est pas relevé) ;
4. **estimation** : charge `0104` × courbe pleine charge approchée du 2.0 Blue dCi 200 ch
   (400 Nm de 1750 à ~3000 tr/min, puissance plafonnée à 147 kW). Sur un diesel, la norme
   SAE définit la charge comme le couple divisé par le couple maxi au régime courant :
   l'ordre de grandeur est bon, mais ce n'est pas une mesure. Pour la version 160 ch,
   remplacer `400` par `360` et `147000` par `118000` (soit `1126761`).

Le journal de l'écran Connexion indique la source retenue (`torque : source calcul …`).
Si DDT4all donne directement le couple en Nm, compléter la source UDS de `torque` : elle passe
alors avant l'estimation.

### Appliquer un fichier modifié sans recompiler

*Réglages → Créer le fichier modifiable* copie la config intégrée vers le stockage de l'app.
Depuis l'ordinateur :

```bash
adb pull /sdcard/Android/data/dev.redline.app/files/datasources.json
```

```bash
adb push datasources.json /sdcard/Android/data/dev.redline.app/files/datasources.json
```

puis *Réglages → Recharger la config*. On peut aussi utiliser *Importer un fichier…*. Si ce
fichier est invalide, il est ignoré, la config intégrée est utilisée et la raison s'affiche.
*Revenir à la config intégrée* le supprime.

Une fois les DID validés, les reporter dans `app/src/main/assets/datasources.json` pour qu'ils
soient dans l'APK.

## Architecture

```
:app                      écrans téléphone (tableau de bord, Connexion, Console, Réglages),
                          Android Auto (CarAppService, Session, NavigationTemplate + surface),
                          service au premier plan, TelemetryHub (moteur partagé)
:render                   DashboardRenderer (Canvas), mise en page, thèmes, boucle 60 fps
:telemetry   (Kotlin pur) TelemetryEngine (connexion → init → découverte → polling, reconnexion),
                          Poller (priorités, multi-PID, replis), animations, simulateur, réglages
:obd:elm     (Kotlin pur) ElmSession (une commande à la fois, prompt '>', timeouts),
                          parsing des réponses (ISO-TP, en-têtes 11/29 bits), init, découverte PID
:obd:decode  (Kotlin pur) formules, PID standard, UDS, fichier datasources.json
:obd:transport (Kotlin pur) interface de transport, CommandGuard (liste blanche), faux ELM327
:obd:transport-android    Bluetooth Classic (SPP) et BLE (GATT)
```

Tout ce qui est logique (sécurité, parsing, formules, polling, animation, simulation) est en
Kotlin pur et testé sur la JVM. Le simulateur est un faux véhicule branché derrière un faux
ELM327 : en mode simulation, toute la chaîne tourne comme avec la vraie voiture.

Plan détaillé et choix techniques : [docs/PLAN.md](docs/PLAN.md).

## Dépannage

| Symptôme | Piste |
|---|---|
| Redline n'apparaît pas dans Android Auto | *Sources inconnues* non coché (voir plus haut) ; vérifier *Personnaliser le lanceur* ; installer l'APK **debug** ; rebrancher le téléphone (ou couper/remettre le contact) après l'installation |
| « aucun dongle choisi » | choisir le dongle dans *Connexion au dongle…* |
| « permission Bluetooth non accordée » | *Connexion* → *Autoriser le Bluetooth* |
| « connexion SPP impossible » | dongle non appairé, déjà utilisé par une autre app, ou endormi (le rebrancher) ; essayer en BLE |
| « aucun service série BLE reconnu » | le journal liste les services trouvés ; essayer en Bluetooth Classic |
| Véhicule en veille alors que le contact est mis | protocole : vérifier `ATDPN` dans la console ; essayer `"protocol": "0"` (auto) |
| `NO DATA` sur un DID | DID non supporté (`NRC 31`), mauvais en-tête (`header`/`rxHeader`), ou calculateur endormi |
| Jauges lentes (peu de Hz) | normal si le multi-PID est refusé ou si le couple passe en UDS ; limiter les signaux rapides |
| Couple/puissance absents ou à 0 | PID `0162`/`0163` non supportés : le couple est estimé via `0104` (voir le journal) ; pour une vraie mesure, compléter la source UDS de `torque` |
| Une valeur manque alors que son PID est supporté | réponse multi-PID incomplète : l'app redemande le PID seul puis passe en requêtes simples (`réponses multi-PID incomplètes` dans le journal) |

## Licences

- Polices **Orbitron** et **Rajdhani** (SemiBold, Bold) : SIL Open Font License 1.1, voir
  [`third_party/fonts/LICENSE-OFL.txt`](third_party/fonts/LICENSE-OFL.txt).
- Le reste du code est un projet personnel.
