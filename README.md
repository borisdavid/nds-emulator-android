# nds-emulator-android

Émulateur Nintendo DS pour Android, basé sur le cœur de [melonDS](https://melonds.kuribo64.net/), avec pour objectif le jeu à plusieurs par internet et entre téléphones proches.

> Aucun jeu ni BIOS n'est fourni. Utilise tes propres fichiers `.nds`. L'émulateur utilise le BIOS libre intégré à melonDS, donc aucun fichier de console n'est nécessaire.

## Installer

1. Ouvre la page [Releases](../../releases/tag/dev) depuis ton téléphone.
2. Télécharge `ds-emulateur-debug.apk` et ouvre-le (Android te demandera d'autoriser l'installation depuis cette source).
3. Lance « DS Émulateur », touche « Ouvrir une ROM » et choisis ton fichier `.nds`.

Les sauvegardes des jeux sont écrites dans `Android/data/io.github.borisdavid.ndsemu/files/saves/`.

## Feuille de route

| Étape | Contenu | État |
|---|---|---|
| 1 | App Android + cœur melonDS : charger une ROM et jouer | ✅ cette version |
| 2 | Confort sur téléphone : disposition des écrans, boutons configurables, manette Bluetooth, sauvegardes d'état, rendu OpenGL | à venir |
| 3 | Jeu en ligne : la Wi-Fi locale de la DS relayée par internet via un serveur avec code de salon | à venir |
| 4 | Jeu à proximité : Wi-Fi Direct entre téléphones | à venir |

## Architecture

```
external/melonDS/            cœur melonDS (sous-module git, version figée)
app/src/main/cpp/
  core/EmulatorCore.*        une DS émulée : ROM, images, son, touches, sauvegardes
  core/Platform_Android.cpp  implémentation de l'interface Platform de melonDS
  core/MultiplayerBackend.h  point d'extension pour le jeu en réseau (étapes 3 et 4)
  jni/NativeBridge.cpp       pont JNI vers Kotlin
  tests/SmokeTest.cpp        test sur PC avec une mini ROM générée (aucun jeu requis)
app/src/main/java/io/github/borisdavid/ndsemu/
  core/  NativeCore (JNI), EmulationThread (boucle à 59,8 i/s, son), Settings
  ui/    MainActivity (choix de ROM), EmulatorActivity, ScreenView, ControlsView
  input/ DsKey (touches DS et correspondance manette)
```

Le jeu à plusieurs de la DS passe par les fonctions `MP_*` de melonDS. Elles sont toutes redirigées vers un `MultiplayerBackend`, qu'il suffira d'implémenter pour le relais internet puis pour le Wi-Fi Direct, sans toucher au reste.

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
```

GitHub Actions compile l'APK et lance ce test à chaque modification.

## Licence

GPLv3, comme melonDS. Voir [LICENSE](LICENSE).
