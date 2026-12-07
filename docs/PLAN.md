# Redline — plan d'architecture

> **État** : étapes 0 à 8 réalisées. Reste à valider dans la voiture : débit réel, PID
> supportés par la Talisman et DID Renault (voir le README, « Compléter le fichier de config »).
>
> Écarts par rapport au plan initial :
> - la liste blanche est dans `:obd:transport` (au niveau du transport) plutôt que `:obd:elm` ;
> - la console prend un verrou de bus partagé avec le polling (séquences `ATSH` + `22` atomiques) ;
> - `datasources.json` peut être remplacé sans recompiler (stockage de l'app, `adb push`).

Tableau de bord Android Auto (OBD-II) pour Renault Talisman 2.0 Blue dCi, app perso installée en sideload.

## 1. Vue d'ensemble

```
 ┌───────────────────────── :app (Android) ─────────────────────────┐
 │  PhoneActivity (SurfaceView)   DebugConsole   Settings           │
 │  car/ DashCarAppService → Session → DashScreen (NavigationTemplate│
 │       + SurfaceCallback → SurfaceRenderLoop (Choreographer))     │
 │  TelemetryService (foreground, possède la connexion OBD)         │
 └──────────────┬──────────────────────────────┬────────────────────┘
                │ StateFlow<DashboardState>    │ draw(canvas, area, state)
 ┌──────────────▼──────────────┐   ┌───────────▼───────────────────┐
 │ :telemetry (Kotlin pur)     │   │ :render (Android lib, Canvas)  │
 │  PollScheduler (priorités)  │   │  DashboardRenderer, Gauge,     │
 │  PowerCalc, Simulator       │   │  MiniGauge, Theme jour/nuit,   │
 │  Animator (lissage, peak)   │   │  Layout (visible/stable area)  │
 └──────────────┬──────────────┘   └───────────────────────────────┘
 ┌──────────────▼──────────────┐
 │ :obd:decode (Kotlin pur)    │  config JSON → DataSource, Formula
 │  PID bitmaps, UDS 62 xx xx  │  (petit évaluateur A,B,C… + − × ÷)
 └──────────────┬──────────────┘
 ┌──────────────▼──────────────┐
 │ :obd:elm (Kotlin pur)       │  ElmSession : file de commandes,
 │  CommandGuard (liste blanche)│ framing '>', timeouts, init, parsing
 └──────────────┬──────────────┘
 ┌──────────────▼──────────────┐
 │ :obd:transport (interface)  │  RawTransport { connect; write; reads }
 │ :obd:transport-android      │  SppTransport (RFCOMM) / BleTransport
 └─────────────────────────────┘  (GATT notify + write)
```

Principe : tout ce qui est logique (parsing, sécurité, formules, planification,
animation, simulation) est en **Kotlin/JVM pur**, testable avec `./gradlew test`
sans appareil. Seuls le transport Bluetooth, le rendu Canvas et l'intégration
Android Auto dépendent d'Android.

## 2. Modules

| Module | Type | Rôle |
|---|---|---|
| `:obd:transport` | Kotlin pur | Interface `RawTransport` (`connect()`, `write(bytes)`, `incoming: Flow<ByteArray>`, `state`), + `FakeElmTransport` (émulateur ELM scriptable pour les tests et la simu). |
| `:obd:transport-android` | Android lib | `SppTransport` (UUID SPP `00001101-…`), `BleTransport` (découverte auto d'un service exposant une caractéristique *notify* + une *write*, avec surcharge possible dans les réglages : FFF0/FFF1/FFF2 sur la plupart des Vgate). |
| `:obd:elm` | Kotlin pur | `ElmSession` : envoie une commande, accumule jusqu'au prompt `>`, timeout par commande, une seule commande en vol. Séquence d'init, parsing des réponses (`NO DATA`, `?`, `CAN ERROR`, `STOPPED`, `SEARCHING...`, `UNABLE TO CONNECT`, multi-trame ISO-TP avec `ATH1`). **`CommandGuard`** ici. |
| `:obd:decode` | Kotlin pur | Décodage des bitmaps `0100/0120/0140/0160`, formules SAE des PID standard, réponses UDS `62 DID…`, chargement et validation de `datasources.json`, évaluateur de formules. |
| `:telemetry` | Kotlin pur | `PollScheduler` (échéances par priorité, requêtes multi-PID `01 0C 62 63` en CAN), `PowerCalc`, `Simulator`, `GaugeAnimator` (lissage + ressort critique + peak hold). Expose `StateFlow<DashboardState>`. |
| `:render` | Android lib | `DashboardRenderer.draw(canvas, visibleRect, stableRect, frame)` : même code pour le téléphone et la voiture. Mise en page proportionnelle (aucune taille en px codée en dur). |
| `:app` | Application | Service premier plan, écran téléphone, console debug, réglages, `CarAppService`. |

## 3. Sécurité : lecture seule garantie par construction

Implémentation : `obd/transport/src/main/kotlin/dev/redline/obd/transport/CommandGuard.kt`.

1. **Au niveau du transport** : `ObdConnection.write()` (Bluetooth Classic, BLE, simulateur)
   n'accepte qu'un `GuardedCommand`, dont le constructeur est `internal` au module transport.
   Seul `CommandGuard.check()` peut en fabriquer un. La console debug passe par le même
   chemin : impossible de contourner la garde, même en mode brut.
2. **Liste blanche, pas liste noire** :
   - Requêtes véhicule : `01` (1 à 6 PID), `09` (1 PID), `22` (1 à 3 DID), `10 01` exactement.
     Tout autre service est refusé (`04`, `14`, `2E`, `31`, `11`, `27`, `10 xx≠01`, `2F`, `3E`…).
   - Commandes AT : liste fermée de réglages de l'interface. Refus notables :
     - `ATCAF0` : sans formatage automatique, l'octet PCI devient libre et `01 11` serait
       en réalité une requête `11` (ECUReset) déguisée en mode 01 ;
     - `ATFCSD` autorisé uniquement pour une trame de contrôle de flux `30 xx xx`
       (sinon on pourrait forger n'importe quelle trame) ;
     - `ATWM`/`ATSW` (messages périodiques émis sur le bus), `ATPP` (EEPROM du dongle),
       `ATBRD`, `ATMA`, `ATBI`, `ATCF/ATCM`, commandes `ST…`.
   - Ligne vide refusée : pour un ELM327, un retour chariot seul répète la dernière commande.
   - Normalisation avant contrôle : majuscules, suppression des espaces, refus de tout
     caractère de contrôle (`\r`, `\n`, NUL) : pas de commandes chaînées.
3. Tests unitaires exhaustifs (`CommandGuardTest`) : les 256 services, les 256
   sous-fonctions de `10`, tentatives de contournement ; et un test de session vérifiant
   qu'une commande refusée n'atteint jamais le dongle.

## 4. Couche OBD

- **Init** : `ATZ` (attente ~1 s) → `ATE0` → `ATL0` → `ATS0` → `ATH0` → `ATAT1` →
  `ATSP6` (ISO 15765 CAN 11 bits 500 kbit/s, configurable, repli `ATSP0`) → `0100` pour
  valider. `ATH1` uniquement pendant la découverte et pour les requêtes UDS (pour vérifier
  l'émetteur), puis retour `ATH0`.
- **Découverte** : `0100/0120/0140/0160` → liste des PID supportés, journalisée et visible
  dans la console debug.
- **Sources** (`app/src/main/assets/datasources.json`, surchargeable par un fichier dans le
  stockage de l'app) : pour chaque signal une liste ordonnée de sources ; la première
  supportée et qui répond est retenue.

```json
{
  "signals": {
    "rpm":        [{ "type": "pid", "pid": "0C", "formula": "(A*256+B)/4" }],
    "coolant":    [{ "type": "pid", "pid": "05", "formula": "A-40" }],
    "battery":    [{ "type": "at",  "cmd": "ATRV" },
                   { "type": "pid", "pid": "42", "formula": "(A*256+B)/1000" }],
    "torque":     [{ "type": "pid_product", "pids": ["62", "63"],
                     "formula": "(A62-125)/100 * (A63*256+B63)" },
                   { "type": "uds", "header": "7E0", "rxHeader": "7E8",
                     "did": "TODO", "formula": "TODO", "enabled": false }],
    "oilTemp":    [{ "type": "pid", "pid": "5C", "formula": "A-40" },
                   { "type": "uds", "header": "7E0", "rxHeader": "7E8",
                     "did": "TODO", "formula": "TODO", "enabled": false }]
  }
}
```

  Les DID Renault restent `TODO` : aucune valeur inventée. En-têtes `7E0/7E8` mis en
  placeholder **à confirmer** dans DDT4all.
- **Polling** : planificateur par échéance. Couple + régime en continu (requête groupée
  `010C6263` quand le CAN le permet, sinon alternance), batterie ~2 s, températures ~3 s.
  Une requête lente ne bloque jamais les jauges principales plus d'un cycle.
- **Reconnexion** : machine d'états `Disconnected → Connecting → Initializing → Polling`
  avec backoff exponentiel plafonné (1 s → 30 s). `NO DATA` répétés / `UNABLE TO CONNECT`
  = contact coupé → état « Véhicule en veille », sondage lent, aucune exception remontée.

## 5. Calculs et animation

- `P(kW) = C × rpm × 2π / 60 / 1000`, `ch = kW × 1,3596`. Couple négatif (frein moteur)
  ramené à 0 pour l'affichage.
- Échantillons horodatés (5–15 Hz) → filtre exponentiel léger (τ ≈ 80 ms) sur la cible →
  aiguille pilotée par un ressort amorti critique, intégré à chaque vsync (60 fps,
  `Choreographer`). Résultat : mouvement fluide, sans dépassement ni retard notable.
- Peak hold : maintien 3 s, puis décroissance douce (configurable).
- Simulation : `SimulatedVehicle` (200 ch / 400 Nm, cycle de conduite, montée en température
  accélérée) répond derrière le faux ELM327 : en mode simulation toute la chaîne tourne
  (liste blanche, parsing, polling, repli des sources), pas seulement le rendu.
- Couleur d'arc : interpolation cyan → orange → rouge selon la fraction d'échelle.

## 6. Rendu et Android Auto

- `DashboardRenderer` dessine dans le rectangle **stable** (contenu important) et peut
  étendre le fond dans le rectangle **visible**. Deux jauges côte à côte en paysage large,
  empilées en portrait ; mini-jauges (eau, huile, batterie) dessous ; pastille de connexion
  dans un coin.
- Fond sombre, police digitale (monospace / police intégrée type « Orbitron »-like libre
  de droits, OFL), lueurs via `BlurMaskFilter` sur un calque mis en cache. Thème nuit
  plus sombre et lueur réduite, basculé via `CarContext.isDarkMode`.
- Android Auto : catégorie `androidx.car.app.category.NAVIGATION`, permissions
  `androidx.car.app.NAVIGATION_TEMPLATES` et `androidx.car.app.ACCESS_SURFACE`,
  `NavigationTemplate` avec un `ActionStrip` minimal (menu, mode simu), `SurfaceCallback`
  avec `onVisibleAreaChanged` / `onStableAreaChanged`, rendu via `lockHardwareCanvas()`.
- Écran téléphone : `SurfaceView` + le même renderer et la même boucle.

## 7. Étapes (chacune livrable et testable)

| # | Étape | Comment on vérifie |
|---|---|---|
| 0 | Squelette Gradle multi-modules (version catalog, Kotlin, AGP), CI locale `./gradlew test` | build vert |
| 1 | `:obd:decode` : formules, bitmaps PID, évaluateur, chargement `datasources.json`, `PowerCalc` | tests unitaires |
| 2 | `:obd:elm` : `CommandGuard`, framing, parsing, init, `FakeElmTransport` | tests unitaires (dialogues ELM scriptés, y compris réponses de clones bancales) |
| 3 | `:telemetry` : scheduler, simulateur, animateur, peak hold | tests unitaires avec horloge virtuelle |
| 4 | `:render` + écran téléphone en mode simulation | APK installable ; captures générées en test (Robolectric, rendu natif) |
| 5 | Android Auto (`CarAppService`, surface, zones) | DHU en mode simulation |
| 6 | Transports SPP + BLE, service premier plan, reconnexion | sur la voiture avec le dongle |
| 7 | Console debug (requête brute → réponse, découverte PID) + réglages (échelles, seuils, dongle) | sur la voiture : valider les DID |
| 8 | README : build, sideload, mode dev Android Auto, DHU, compléter la config | relecture |

## 8. Points d'attention

- Les PID `0162/0163/015C` ne sont peut-être pas exposés par l'EDC de la Talisman (XTool lit
  probablement en UDS) : d'où la console debug et le fichier de config.
- Une passerelle de sécurité (SGW) peut filtrer certaines requêtes UDS sur la prise OBD ;
  la lecture (`22`) passe en général, l'écriture est de toute façon interdite par l'app.
- `ATRV` mesure la tension à la broche 16 du dongle (légèrement sous la tension batterie).
- Un seul fournisseur de navigation actif à la fois dans Android Auto (accepté).
