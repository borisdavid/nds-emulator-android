# Serveur de jeu en ligne (relais)

Petit serveur qui relie les téléphones d'un même **salon** : chaque console émulée envoie ses messages Wi-Fi locaux (ceux qu'utilisent les jeux DS pour jouer à plusieurs) au serveur, qui les transmet aux autres joueurs du salon. Le serveur ne regarde pas le contenu des messages et ne garde rien.

Il tourne sur **Cloudflare Workers** (Durable Objects), dont l'offre gratuite suffit pour jouer entre amis, sans carte bancaire.

L'application utilise par défaut le serveur `https://ds-emulateur-relais.bdavid-b99.workers.dev` : rien à régler pour jouer. Il est redéployé automatiquement par Cloudflare à chaque modification de `server/` sur `main`.

## Installer son propre serveur (gratuit, ~5 minutes, faisable depuis un téléphone)

1. Crée un compte gratuit sur [dash.cloudflare.com/sign-up](https://dash.cloudflare.com/sign-up) et valide ton adresse e-mail.
2. Ouvre ce lien et suis les étapes (connecte ton compte GitHub quand c'est demandé, garde les valeurs proposées, puis « Create and deploy ») :

   [![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/borisdavid/nds-emulator-android/tree/main/server)

3. À la fin, Cloudflare affiche l'adresse du serveur, du type `https://ds-emulateur-relais.<ton-nom>.workers.dev`. Ouvre-la : la page doit afficher « Serveur de jeu en ligne DS Émulateur : OK ».
4. Dans l'application : **Réglages → Jeu en ligne → Adresse du serveur**, colle cette adresse (vide = serveur par défaut). Tous les joueurs doivent mettre la même.

### Ce que permet l'offre gratuite

Cloudflare compte les messages reçus par le serveur (100 000 « requêtes » par jour, 20 messages = 1 requête). Une partie à deux envoie quelques centaines de messages par seconde pendant les phases de jeu sans fil, soit **environ 2 heures de jeu à plusieurs par jour** (les menus et l'attente ne comptent presque pas). Au-delà, le serveur refuse les messages jusqu'à minuit (heure UTC) : rien n'est facturé. L'offre payante (5 $/mois) lève cette limite.

## En ligne de commande

```sh
cd server
npm install
npx wrangler login
npx wrangler deploy
```

## Développer et tester

```sh
npm install
npx wrangler dev          # serveur local sur http://127.0.0.1:8787
npm test                  # dans un autre terminal
```

## Protocole

Une WebSocket par joueur : `wss://<serveur>/room/<CODE>?v=1&name=<pseudo>&game=<jeu>`, avec `&create=1` pour créer le salon. Réponses HTTP en cas de refus : 404 (salon inexistant), 409 (code déjà pris), 403 (salon complet, 16 joueurs), 426 (version différente).

Messages binaires, le 2e octet est la cible à l'envoi (0xFF = tout le monde) et l'expéditeur à la réception :

| Octet 0 | Sens | Contenu |
|---|---|---|
| 1 | ↔ | trame Wi-Fi DS : type (0 normal, 1 CMD, 2 réponse, 3 ack), AID (2 octets), horodatage (8 octets), trame |
| 2 | ↔ | le Wi-Fi du jeu s'allume |
| 3 | ↔ | le Wi-Fi du jeu s'éteint |
| 4 | ← | un joueur a quitté le salon |

Messages texte (JSON) du serveur : `welcome` (ton numéro et la liste des joueurs) et `players` (quelqu'un arrive ou part).

Le côté téléphone est dans `app/src/main/cpp/core/RelayBackend.cpp` (émulation) et `app/src/main/java/.../net/OnlineSession.kt` (connexion).
