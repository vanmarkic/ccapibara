# RP Sync — backup Canon EOS RP → Infomaniak kDrive

App Android personnelle : récupère les photos du boîtier en Wi-Fi (CCAPI), les range dans
`Pictures/EOS RP/{date}/`, les partage (original ou redimensionné), et les sauvegarde sur kDrive
selon trois modes. Installation manuelle par APK, sans Play Store.

> **État** : code complet des phases 1 à 6, **non testé sur le boîtier**. La CCAPI ne répond pas encore
> sur le RP (port 8080 refusé, cf. `docs/hardware-notes.md`) : les formats de réponse restent des
> hypothèses isolées dans `CcapiHypotheses`. Voir « Ce qui est vérifié » plus bas.

## Prérequis

1. **Activer la CCAPI sur le boîtier.** Il faut s'inscrire au programme développeur Canon et utiliser
   son outil d'activation. Firmware ≥ 1.1.0 (le boîtier testé est en 1.6.0).
   Une fois activée, une connexion CCAPI apparaît dans les fonctions Wi-Fi du boîtier, qui affiche alors
   son IP et son port (non vérifié sur ce boîtier). Le mode « connexion smartphone » (Camera Connect)
   ne suffit pas.
2. **kDrive** (modes 1 et 2 avec vérification) : offre payante (WebDAV), identifiant kDrive (ID numérique
   de `https://{ID}.connect.kdrive.infomaniak.com`), e-mail du compte, et un **mot de passe
   d'application** (la 2FA impose ce mot de passe, pas le mot de passe du compte).

## Installation

1. Copier l'APK sur le téléphone, l'ouvrir, autoriser « sources inconnues » pour le gestionnaire de fichiers.
2. Au premier lancement, autoriser les notifications (progression des transferts, erreurs).
3. Connecter le téléphone au Wi-Fi du boîtier. Si Android demande s'il faut rester connecté sans
   Internet : **Oui**. Sinon, renseigner le SSID et le mot de passe dans les réglages : l'app demande
   alors la connexion elle-même.
4. Laisser l'IP vide pour utiliser la passerelle Wi-Fi. En mode point d'accès, c'est le boîtier :
   `192.168.1.2` est vérifié sur ce RP. En mode infrastructure (box ou hotspot), saisir l'IP
   affichée par le boîtier.

## Connexion USB-C

Brancher l'appareil photo au téléphone en USB-C donne la même galerie, la même copie et le même backup qu'en Wi-Fi.
L'USB est prioritaire quand les deux sont disponibles. Au branchement, Android propose d'ouvrir RP Sync : cocher
« toujours » mémorise l'autorisation. Lecture seule : rien n'est jamais écrit ni supprimé sur la carte.
En USB, l'aperçu plein écran est la vignette agrandie. Une photo vue en Wi-Fi puis en USB est la même ligne : la clé
est commune à Android et macOS (`docs/android/usb-key-contract-review.md`).

## Modes de backup

| Mode | Qui uploade | État final | Suppression locale |
|---|---|---|---|
| 0 — Manuel (défaut) | vous, via « Partager → Original » | `DOWNLOADED`, marqué « partagée le … » | jamais |
| 1 — Via l'app kDrive | la synchro photo de l'app kDrive, configurée sur `Pictures/EOS RP` | `DOWNLOADED` (« backup délégué, non vérifié »), `VERIFIED` si PROPFIND confirme | jamais |
| 2 — WebDAV direct | cette app (PUT, Content-Length exact, jamais d'écrasement) | `VERIFIED` après PROPFIND | après N jours (30 par défaut) |

**En mode 2, désactivez la synchro photo de l'app kDrive sur ce dossier**, sinon chaque fichier
partira deux fois. Rien n'est jamais supprimé sur la carte du boîtier.

Arborescence distante (mode 2) : `/{racine}/EOS RP/{YYYY}/{YYYY-MM-DD}/{nom}`. En cas de collision,
le nom est suffixé (`_1`, `_2`…).

## Build

```sh
# SDK : compileSdk 37.1, build-tools 37 ; JDK 17+
export RPSYNC_KEYSTORE=/chemin/rpsync.jks RPSYNC_KEYSTORE_PASSWORD=… RPSYNC_KEY_ALIAS=… RPSYNC_KEY_PASSWORD=…
./gradlew :app:assembleRelease          # APK signé ; sans RPSYNC_KEYSTORE : non signé
./gradlew :app:testDebugUnitTest
```
La clé de signature n'est jamais commitée (`*.jks` est dans `.gitignore`). **Gardez-la** : sans elle,
une mise à jour impose de désinstaller l'app, ce qui efface l'index et les identifiants chiffrés.

Module `:probe` : sonde CCAPI de la phase 0 (APK séparé). `tools/ccapi-probe.sh` : même sonde en curl.

## Architecture

- `scheduler/` : `CameraRequestScheduler`, file unique de toutes les requêtes CCAPI. Elle gère :
  - les priorités, de la plus haute à la plus basse : plein écran, vignettes visibles, préchargement, backup ;
  - l'annulation des vignettes sorties de l'écran ;
  - une concurrence adaptative mesurée séparément pour les petites requêtes et pour les originaux ;
  - un disjoncteur et des retries avec jitter.
- `data/camera/` : connexion au boîtier (Wi-Fi via `requestNetwork` + `socketFactory`, jamais
  `bindProcessToNetwork`), client CCAPI générique, index incrémental Room, event polling.
- `data/backup/` : téléchargement atomique (MediaStore `IS_PENDING`), cibles `BackupTarget`, service WebDAV.
- `data/media/` : cache persistant des vignettes et aperçus, extraction du JPEG embarqué des CR3, résolution des aperçus.
- `work/` : WorkManager (synchro, upload, vérification, nettoyage), service au premier plan `dataSync`.
- `share/` : préparation du partage (téléchargement à la demande, redimensionnement), intent `SEND_MULTIPLE`.

## Ce qui est vérifié

| Élément | Statut |
|---|---|
| Machine à états, clé de dédoublonnage, chemins distants, presets | tests unitaires |
| Scheduler : priorités, annulation, pause/reprise du backup, montée/plateau/recul, disjoncteur | tests unitaires (temps virtuel) |
| WebDAV : MKCOL/PUT/PROPFIND, Content-Length exact, pas de chunked, collisions, reprise sans doublon, 401, 507 | faux serveur (MockWebServer) |
| CCAPI : coupure en plein téléchargement, 404 (carte retirée), 503 → disjoncteur → reprise, annulation | faux serveur avec formes JSON **inventées** |
| CCAPI réelle (endpoints, `?kind=`, pagination, event polling) | **non testé** : le boîtier refuse le port 8080 |
| Indexation MediaStore des CR3, partage vers l'app kDrive | **non testé** : consigné à l'exécution dans Réglages → Avancé → Debug |
| JPEG embarqué des CR3 | testé sur un CR3 **synthétique** uniquement |
| Batterie faible du boîtier | **non géré** : aucun signal CCAPI confirmé |
| Clé commune Android/macOS, migration des bases existantes | tests unitaires (valeur de référence partagée) + migration Room réelle |
| USB : scan, chemins, taille > 4 Go, reprise par morceaux, index | faux appareil PTP |
| USB réel (MtpDevice, autorisation, décodage de ModificationDate par Android) | **non testé** sur le RP depuis Android ; dates, casse et tailles vérifiées en USB par la session macOS |

## Dépannage

- **« le boîtier ne répond pas sur …:8080 »** : CCAPI non activée, mauvais mode Wi-Fi sur le boîtier,
  ou mauvais port. Le bouton « Ports » de la sonde liste les ports ouverts.
- **« Wi-Fi du boîtier introuvable »** : le téléphone n'est pas sur le Wi-Fi du boîtier et aucun SSID n'est renseigné.
- **Upload bloqué « aucun Wi-Fi avec Internet »** : sur le Wi-Fi du boîtier, l'upload passe par le
  cellulaire. Autorisez « Upload en données mobiles », ou attendez un Wi-Fi avec Internet.
- **401** : mot de passe d'application révoqué → en créer un nouveau dans le compte Infomaniak.
- **507** : quota kDrive plein. Les uploads s'arrêtent, rien n'est supprimé localement.
- **Logs** : Réglages → Options avancées → Exporter les logs (les identifiants sont masqués).
