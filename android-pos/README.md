# Kudizy POS – application Android

Application Android (Kotlin, Jetpack Compose) qui affiche la caisse dans une WebView et imprime les tickets en Bluetooth (ESC/POS, 80 mm).

**Phase actuelle : test d'impression.** L'application ouvre la page `app/src/main/assets/print-test/index.html`, embarquée dans l'APK et utilisable hors ligne. C'est l'équivalent Android de `/print-test` (Windows).

- Contrat du pont pour le développeur front : [BRIDGE.md](BRIDGE.md)
- Android 10 (API 29) minimum.

## Lancer

```bash
cd android-pos
./gradlew :app:installDebug      # appareil branché en USB (débogage USB activé)
./gradlew :app:testDebugUnitTest # tests unitaires (encodage ESC/POS, file d'impression)
```

Ou ouvrir `android-pos/` dans Android Studio, puis cliquer sur ▶.

Déboguer la page : Chrome sur l'ordinateur → `chrome://inspect` (builds debug uniquement).

## Tester sans imprimante (émulateur)

L'émulateur n'a pas de Bluetooth. On utilise alors le simulateur d'imprimante réseau :

```bash
docker run -d --name imprimante-virtuelle -p 9100:9100 -p 8080:80 gilbertfl/escpos-netprinter:3.2
# Mac Apple Silicon : ajouter --platform linux/amd64
```

Dans la page : section 2, choisir « Réseau (IP) », adresse `10.0.2.2:9100`, puis Enregistrer. Les tickets s'affichent sur http://localhost:8080.

Sur un vrai téléphone branché en USB : lancer `./scripts/imprimante-virtuelle.sh`, puis utiliser l'adresse `127.0.0.1:9100`. À relancer après chaque rebranchement USB.

Le script publie le simulateur sur le port **19100** du Mac (`-p 19100:9100`) et fait `adb reverse tcp:9100 tcp:19100`. Le port 9100 du Mac est évité car Flutter DevTools l'occupe souvent : les tickets y seraient « imprimés » sans jamais arriver au simulateur.

## Architecture

```
ui/        MainActivity (Compose), WebShell (WebView, retour, écran « Réessayer »)
bridge/    PrintBridge (window.KudizyPrint), BridgeProtocol (format JSON), TicketParser
printing/  PrinterService (cas d'usage), PrintQueue (ordre, doublons, reconnexion),
           escpos/ (encodage, pages de code, état DLE EOT), transport/ (Bluetooth SPP, BLE, TCP),
           bluetooth/ (autorisations, recherche, appairage), PrinterRepository (imprimante mémorisée)
AppContainer  relie le tout (sans framework d'injection de dépendances)
```

Règle de dépendance : `ui → bridge → printing`. La couche `printing` ne connaît ni la WebView ni le JSON.

## Imprimantes BLE

Certaines imprimantes ne parlent qu'en Bluetooth Low Energy (affichées « (BLE) » dans la liste) ou refusent l'appairage classique. L'app les utilise en BLE, sans appairage : elle écrit les tickets par paquets dans le service `18F0` (ou un autre service connu, voir `GattPrinterProfile.kt`).

Si une imprimante BLE est connectée mais reste « introuvable », chercher la ligne `BleTransport` dans logcat : elle liste les services de l'imprimante, à ajouter à `KNOWN_PRINTER_SERVICES`.

## Passer à la vraie caisse

Dans `ui/WebConfig.kt` : remplacer `START_URL` par l'URL de la caisse, et ajouter son origine à `BRIDGE_ORIGINS`.
