# nds-emulator-android

Émulateur Nintendo DS pour Android, basé sur le cœur de [melonDS](https://melonds.kuribo64.net/), avec pour objectif le jeu à plusieurs par internet et entre téléphones proches.

> Aucun jeu ni BIOS n'est fourni. Utilise tes propres fichiers `.nds`. L'émulateur utilise le BIOS libre intégré à melonDS, donc aucun fichier de console n'est nécessaire.

## Installer

1. Ouvre la page [Releases](../../releases/tag/dev) depuis ton téléphone.
2. Télécharge `ds-emulateur-<version>.apk` (par exemple `ds-emulateur-0.6.0.apk`) et ouvre-le (Android te demandera d'autoriser l'installation depuis cette source).
3. Lance « DS Émulateur », touche « Choisir le dossier des jeux » et sélectionne le dossier qui contient tes fichiers `.nds`.

Depuis la version 0.2.0, l'APK est toujours signé avec la même clé : les nouvelles versions s'installent par-dessus l'ancienne sans rien perdre. (La version 0.1.0 doit être désinstallée une fois.)

**Mises à jour depuis l'appli** (à partir de la version 0.11.0) : quand une nouvelle version est publiée, un bandeau vert apparaît sur l'écran d'accueil. Touche-le, puis « Installer ». La première fois, Android demande d'autoriser DS Émulateur à installer des applications. Réglages › Mise à jour de l'appli permet aussi de chercher une nouvelle version ou de désactiver la recherche automatique.

Les sauvegardes des jeux sont écrites dans `Android/data/io.github.borisdavid.ndsemu/files/saves/`, les sauvegardes d'état dans `.../files/states/` (au format melonDS : `jeu.ml1` à `jeu.ml5` pour les emplacements, `jeu.quick1.mls` à `jeu.quick3.mls` pour les rapides, utilisables aussi dans melonDS sur PC).

**Tes sauvegardes survivent à une désinstallation** : l'appli recopie automatiquement les sauvegardes de jeu et les save states dans un dossier `Sauvegardes DS` à l'intérieur de ton dossier de jeux (ou dans un autre dossier choisi dans Réglages › Sauvegardes). Au lancement d'un jeu, la copie la plus récente est utilisée : après une réinstallation ou sur un nouveau téléphone, il suffit de choisir à nouveau le dossier. Réglages › Sauvegardes permet aussi d'exporter tout dans un seul `.zip` (pour Drive, par exemple) et de le réimporter.

Les mises à jour (depuis la v0.2.0) s'installent par-dessus l'ancienne version sans rien effacer : pas besoin de désinstaller.

## Fonctions

- **Bibliothèque** : tous les jeux d'un dossier, avec leur icône et leur titre, et les derniers joués en tête.
- **Écrans** : quatre dispositions (l'un au-dessus de l'autre, côte à côte, un grand et un petit, un seul écran), réglables séparément en portrait et en paysage, et inversion des écrans en un geste.
- **Sauvegardes d'état** : 5 emplacements, plus deux sauvegardes automatiques séparées : une toutes les 5 minutes de jeu (réglable, en pause pendant une partie à plusieurs) et une quand tu quittes le jeu. La plus récente est proposée au lancement suivant.
- **Codes Action Replay** : menu ☰ → « Codes Action Replay » pour coller, activer ou supprimer des codes, jeu par jeu. Ils sont gardés avec les sauvegardes, au format de melonDS (`jeu.mch`), et mis en pause pendant une partie à plusieurs sauf réglage contraire.
- **Avance rapide** : bouton « » » à l'écran ou gâchette R2, de ×2 à la vitesse maximale.
- **Boutons à l'écran** : opacité, taille et vibration réglables ; ils se masquent quand une manette est utilisée.
- **Disposition libre** : menu ☰ → « Déplacer les boutons et les écrans » pour déplacer et redimensionner chaque bouton et chaque écran (glisser, pincer ou −/+), séparément en portrait et en paysage.
- **Mode tactile seul** : le bouton 🎮 masque tous les boutons de la manette (et les remet).
- **Sauvegarde/chargement rapide** : boutons « Sauv. » et « Charg. » à l'écran. Les 3 dernières sauvegardes rapides sont gardées : un appui long sur « Charg. » permet de revenir à une précédente. Chargé par erreur ? « Annuler le chargement » s'affiche 10 secondes et ramène à la partie juste avant l'appui ; ce retour reste ensuite disponible par un appui long sur « Charg. » ou dans « Charger un état… ».
- **Manette Bluetooth/USB** : stick analogique, gâchettes, et configuration de chaque bouton (y compris sauvegarde/chargement rapide, inversion des écrans, menu).
- **Performances** : recompilateur JIT et rendu 3D sur un second cœur.
- **Jeu local (même Wi-Fi)** : sans internet ni serveur. Chaque joueur lance le même jeu ; l'un choisit menu du jeu → « Jeu local » → « Héberger », les autres « Rejoindre » et touchent la partie trouvée. Les téléphones se parlent directement (UDP), avec quelques millisecondes de délai : les courses et jeux d'action restent fluides.
- **Jeu sans box (Wi-Fi Direct)** : les téléphones se relient directement, sans réseau ni partage de connexion. L'un choisit menu du jeu → « Jeu sans box » → « Héberger » et donne son code à 4 chiffres ; les autres choisissent « Rejoindre » et le tapent. Demande Android 10 sur chaque téléphone.
- **Jeu en ligne** : le Wi-Fi local de la DS passe par internet. Chaque joueur lance le même jeu, l'un crée un salon (menu du jeu → « Jeu en ligne… »), les autres le rejoignent avec son code, puis on utilise le mode multijoueur sans fil du jeu comme avec de vraies consoles. Il faut un serveur relais, gratuit à installer : voir [server/README.md](server/README.md).

### Jeu local : à savoir

- La recherche des parties passe par le broadcast UDP et mDNS. Certaines box les bloquent (réseau « invité », isolement des appareils) : entre alors l'adresse affichée par l'hôte (« Entrer l'adresse »), ou utilise le partage de connexion d'un des téléphones.
- Pendant la partie, l'application garde le Wi-Fi en mode faible latence.

### Jeu en ligne : à savoir

- La DS a été conçue pour jouer à quelques mètres de distance : chaque échange attend la réponse de l'autre console. Par internet, cela ralentit les jeux qui échangent en continu (courses, action) selon la qualité de la connexion. Les échanges et combats (Pokémon…) et les jeux au tour par tour s'en sortent bien. Le Wi-Fi est plus fiable que la 4G/5G.
- Si la partie se coupe, choisis une attente plus longue dans Réglages → Jeu en ligne.
- Rejoins le salon avant de lancer le mode sans fil dans le jeu, et évite de mettre en pause pendant la partie (les autres attendent).

## Feuille de route

| Étape | Contenu | État |
|---|---|---|
| 1 | App Android + cœur melonDS : charger une ROM et jouer | ✅ |
| 2 | Confort sur téléphone : bibliothèque, disposition des écrans, boutons réglables, manette configurable, sauvegardes d'état, avance rapide | ✅ |
| 3 | Jeu en ligne : la Wi-Fi locale de la DS relayée par internet via un serveur avec code de salon | ✅ |
| 4 | Jeu local : même Wi-Fi ou partage de connexion, découverte automatique, UDP direct | ✅ |
| 5 | Wi-Fi Direct (sans box ni partage de connexion), avec un code à 4 chiffres | ✅ cette version |

## Architecture

```
external/melonDS/            cœur melonDS (sous-module git, version figée)
app/src/main/cpp/
  core/EmulatorCore.*        une DS émulée : ROM, images, son, touches, sauvegardes
  core/Platform_Android.cpp  implémentation de l'interface Platform de melonDS
  core/MultiplayerBackend.h  point d'extension pour le jeu en réseau (étapes 3 à 5)
  core/RelayBackend.*        jeu en ligne : Wi-Fi DS <-> messages du serveur relais
  jni/NativeBridge.cpp       pont JNI vers Kotlin
  tests/SmokeTest.cpp        test sur PC avec une mini ROM générée (aucun jeu requis)
  tests/RelayTest.cpp        test du jeu en ligne avec un faux serveur (latence simulée)
app/src/main/java/io/github/borisdavid/ndsemu/
  net/     NetSession ; OnlineSession (serveur relais) ; LanLink + LocalSession
           (jeu local : hôte = relais, UDP direct, découverte broadcast/mDNS) ;
           DirectLink (Wi-Fi Direct : nom et mot de passe du réseau tirés du code)
  core/    NativeCore (JNI), EmulationThread (boucle à 59,8 i/s, son, avance rapide),
           Settings, SaveStates, CheatFile
  library/ RomLibrary (recherche des .nds, titre et icône lus dans la bannière)
  ui/      MainActivity (bibliothèque), EmulatorActivity, ScreenLayout, ScreenView,
           ControlsView, SettingsActivity, GamepadActivity, CheatsActivity
  update/  UpdateSource (version.json et APK de la page Releases), UpdateInstaller
  input/   DsKey, InputMap (boutons de manette -> touches DS ou fonctions)
  net/     OnlineSession (WebSocket vers le relais, salons), NativeRelay (JNI)
server/                      serveur relais (Cloudflare Worker), voir server/README.md
```

Le jeu à plusieurs de la DS passe par les fonctions `MP_*` de melonDS. Elles sont toutes redirigées vers un `MultiplayerBackend`. `RelayBackend` l'implémente pour le jeu en ligne, le jeu local et le Wi-Fi Direct.

## Compiler

Prérequis : JDK 17, SDK Android avec NDK 27, CMake 3.22.

```sh
git clone --recursive https://github.com/borisdavid/nds-emulator-android
cd nds-emulator-android
./gradlew assembleDebug        # APK dans app/build/outputs/apk/debug/
```

Test du code natif sur PC, sans Android :

```sh
cmake -S app/src/main/cpp -B build-host -G Ninja -DCMAKE_BUILD_TYPE=Release
cmake --build build-host --target ndsemu_smoketest
./build-host/ndsemu_smoketest /tmp        # interpréteur
./build-host/ndsemu_smoketest /tmp jit    # recompilateur JIT
cmake --build build-host --target ndsemu_relaytest && ./build-host/ndsemu_relaytest
```

GitHub Actions compile l'APK et lance ce test à chaque modification. Chaque fusion dans `main` publie l'APK et un `version.json` ; les téléphones ne proposent la mise à jour que si `versionCode` (dans `app/build.gradle.kts`) a augmenté.

## Licence

GPLv3, comme melonDS. Voir [LICENSE](LICENSE).
