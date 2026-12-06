# RP Sync — backup Canon EOS RP → Infomaniak kDrive

App Android personnelle. Elle affiche les photos du boîtier, reçues en USB-C ou en Wi-Fi (CCAPI). Elle les partage
(original ou redimensionné) et les envoie **directement de l'appareil vers kDrive, sans rien stocker sur le
téléphone**. Seules restent les vignettes, en cache privé, et un fichier temporaire le temps d'un partage
(`docs/decisions/2026-12-06-aucun-stockage-local.md`). Installation manuelle par APK, sans Play Store.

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

Brancher l'appareil photo au téléphone en USB-C donne la même galerie et le même envoi vers kDrive qu'en Wi-Fi.
L'USB est prioritaire quand les deux sont disponibles. Au branchement, Android propose d'ouvrir RP Sync : cocher
« toujours » mémorise l'autorisation. Lecture seule : rien n'est jamais écrit ni supprimé sur la carte.
En USB, l'aperçu plein écran est la vignette agrandie. Une photo vue en Wi-Fi puis en USB est la même ligne : la clé
est commune à Android et macOS (`docs/android/usb-key-contract-review.md`).

## Signature de retouche

- **Ma signature** (icône baguette de la galerie) définit ta façon de retoucher : préréglage de départ, tons,
  contraste (S / S inversé), retenue des clairs, normalisation. Elle est **relative** : chaque photo est mesurée,
  puis amenée vers ton rendu.
- Elle s'applique partout à l'affichage (galerie, plein écran) et au partage. Bascule « Original » en plein écran.
- Par photo, « Ajuster » règle un **écart** par rapport à la signature (IL, contraste). Si la signature évolue,
  l'écart reste par-dessus.
- **Apprentissage** :
  - suggestion par photo, d'après tes photos semblables déjà réglées (plus proches voisins sur des mesures de scène) ;
  - proposition de faire évoluer la signature seulement si une tendance se retrouve dans plusieurs familles de
    scènes. Rien ne change sans validation.
- « Enregistrer cette version » envoie `{nom}_sig.jpg` sur kDrive, sans copie durable sur le téléphone. Le libellé
  et les réglages sont écrits dans l'EXIF.

## Modes de sauvegarde

| Mode | Ce qui se passe | État final |
|---|---|---|
| Manuel (défaut) | rien ne part tout seul ; partage à la demande (fichier temporaire effacé ensuite) | photos sur l'appareil seulement |
| Directement vers kDrive | chaque photo est lue sur l'appareil et envoyée en flux vers kDrive (PUT, Content-Length exact, jamais d'écrasement), puis vérifiée par PROPFIND | « À l'abri sur kDrive (vérifié) » |

Avant de lire l'appareil, l'app consulte kDrive : une photo déjà présente au même chemin et avec la même taille,
envoyée par le Mac ou par une installation précédente, est adoptée sans transfert. Si la taille diffère, le nom
reçoit un suffixe (`_1`, `_2`…). Rien n'est jamais supprimé sur la carte de l'appareil.

Arborescence distante : `/{racine}/EOS RP/{YYYY}/{YYYY-MM-DD}/{nom}`.

Le mode « Avec l'app kDrive » des versions ≤ 0.3 a été retiré : il imposait une copie sur le téléphone.
Un réglage enregistré avec ce mode repasse en Manuel. Les copies faites par ces versions dans
`Pictures/EOS RP/` ne sont pas effacées automatiquement.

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
- `data/backup/` : envoi en flux appareil → kDrive (`CameraStream`, `WebDavService.uploadFromCamera`), copies temporaires pour le partage.
- `data/usb/` : connexion USB-C (PTP via `MtpDevice`), index USB.
- `data/media/` : cache des vignettes (seul stockage durable), aperçus en mémoire, JPEG embarqué des CR3.
- `work/` : WorkManager (sauvegarde, nettoyage des temporaires), service au premier plan `dataSync`.
- `share/` : préparation du partage (copie temporaire, redimensionnement), intent `SEND_MULTIPLE`.

## Ce qui est vérifié

| Élément | Statut |
|---|---|
| Machine à états, clé de dédoublonnage, chemins distants, presets | tests unitaires |
| Scheduler : priorités, annulation, pause/reprise du backup, montée/plateau/recul, disjoncteur | tests unitaires (temps virtuel) |
| WebDAV : MKCOL/PUT/PROPFIND, Content-Length exact, pas de chunked, collisions, reprise sans doublon, adoption d'un fichier déjà présent, 401, 507 | faux serveur (MockWebServer) |
| Envoi en flux appareil → kDrive (tampon mémoire 1 Mio, erreur appareil remontée, appareil non relu si déjà sur kDrive) | faux appareil + faux serveur |
| Envoi réel vers le kDrive de l'utilisateur | **non testé** (connexion WebDAV vérifiée seulement) |
| CCAPI : coupure en plein téléchargement, 404 (carte retirée), 503 → disjoncteur → reprise, annulation | faux serveur avec formes JSON **inventées** |
| CCAPI réelle (endpoints, `?kind=`, pagination, event polling) | **non testé** : le boîtier refuse le port 8080 |
| JPEG embarqué des CR3 | testé sur un CR3 **synthétique** uniquement |
| Batterie faible du boîtier | **non géré** : aucun signal CCAPI confirmé |
| Clé commune Android/macOS, migration des bases existantes | tests unitaires (valeur de référence partagée) + migration Room réelle |
| USB : scan, chemins, taille > 4 Go, reprise par morceaux, index | faux appareil PTP |
| USB réel (MtpDevice, autorisation, décodage de ModificationDate par Android) | **non testé** sur le RP depuis Android ; dates, casse et tailles vérifiées en USB par la session macOS |

## Dépannage

- **« le boîtier ne répond pas sur …:8080 »** : CCAPI non activée, mauvais mode Wi-Fi sur le boîtier,
  ou mauvais port. Le bouton « Ports » de la sonde liste les ports ouverts.
- **« Wi-Fi du boîtier introuvable »** : le téléphone n'est pas sur le Wi-Fi du boîtier et aucun SSID n'est renseigné.
- **Rien ne part vers kDrive en Wi-Fi** : sur le Wi-Fi de l'appareil, Internet passe par le cellulaire.
  Autorisez « Envoyer aussi en données mobiles », ou branchez l'appareil en USB-C (le Wi-Fi du téléphone sert alors).
- **401** : mot de passe d'application révoqué → en créer un nouveau dans le compte Infomaniak.
- **507** : quota kDrive plein. Les envois s'arrêtent.
- **Logs** : Réglages → Options avancées → Exporter les logs (les identifiants sont masqués).
