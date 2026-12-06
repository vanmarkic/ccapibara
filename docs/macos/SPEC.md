# RP Sync macOS — spécification et plan

État : **spec v1 et plan validés (2026-12-05)**. Phase en cours : IMPLEMENT (tâches 1 à 14 faites, 124 tests ; reste la validation sur matériel réel).
Feature 2 (visages) : validée sur le principe, spec détaillée après la v1. Feature 4 (photos kDrive dans le client Mac) : validée (2026-12-06). Feature 3 (USB-C) : validée (2026-12-06) — macOS dans cette session, Android dans la session « rp sync ».

## Feature 1 — Galerie, téléchargement, backup kDrive (Swift natif)

**Problème.** Récupérer les photos du RP et les sauvegarder sur kDrive depuis le Mac, sans passer
par le téléphone ni par EOS Utility.

**User story.** En tant que propriétaire du RP, je veux voir la carte depuis mon Mac, télécharger les
originaux dans un dossier rangé par date et les envoyer sur kDrive, pour avoir un backup vérifié
sans sortir la carte SD.

### Critères d'acceptation

Connexion
- [ ] Boîtier en mode infrastructure sur le même Wi-Fi, IP saisie (défaut `192.168.0.244:8080`,
      mémorisée) → « Connecté — Canon EOS RP ».
- [ ] Boîtier muet → état « Reconnexion », backoff, la galerie déjà chargée reste affichée.
- [ ] Connecté et inactif → ping toutes les 20 s (autopoweroff 30 s, displayoff 15 s).

Galerie
- [ ] Grille de vignettes groupées par jour ; vidéos signalées.
- [ ] Clic → aperçu `display` ; MP4 (`display` → 400) → vignette, sans erreur.
- [ ] Plein écran : boutons ← → et touches fléchées pour passer à la photo voisine
      (masqués au bord).
- [ ] File unique, plafonds vignettes 5 (départ 2) / aperçus 2 / originaux 1 ; recul sur 503 et
      sur p95 > max(base × 3, 250 ms) ; disjoncteur après N échecs.
- [ ] Vignettes et aperçus en cache disque : galerie consultable hors connexion.

Téléchargement
- [ ] Original → `~/Pictures/EOS RP/{YYYY-MM-DD}/{nom}` via `{nom}.part`, renommé si la taille
      correspond (info CCAPI, sinon Content-Length).
- [ ] Reprise depuis la taille du `.part` (`Range: bytes=N-`) ; 200 au lieu de 206 → repart de zéro.
- [ ] Machine à états identique à Android : DISCOVERED → DOWNLOADING → DOWNLOADED → UPLOADING →
      UPLOADED → VERIFIED, + FAILED (mémorise l'étape) et « réessayer ».

Backup kDrive (WebDAV)
- [ ] **Le Mac ne garde aucune copie pendant la sauvegarde** (décision 2026-12-06, option A) : kDrive est
      consulté d'abord ; photo déjà présente (même chemin, même taille) → VERIFIED sans copie ; sinon copie
      dans un dossier temporaire (`~/Library/Caches/RP Sync/staging`), envoi, PROPFIND, puis suppression de la
      copie. Seul « Copier sur ce Mac » écrit dans `~/Pictures/EOS RP`, sans changer l'état de sauvegarde.
- [ ] Configuré (ID kDrive, e-mail, mot de passe d'application) → PUT vers
      `/{racine}/EOS RP/{YYYY}/{YYYY-MM-DD}/{nom}`, jamais d'écrasement (`_1`, `_2`…).
- [ ] VERIFIED seulement après PROPFIND confirmant la taille.
- [ ] Mode manuel : téléchargement local seulement.

Sécurité
- [ ] Mot de passe kDrive dans le Trousseau, jamais dans un fichier ni un log.
- [ ] HTTP clair limité au réseau local (ATS `NSAllowsLocalNetworking`) ; kDrive en HTTPS.
- [ ] Aucun DELETE ni écriture vers le boîtier : le client CCAPI n'émet que des GET.

### Hors périmètre v1
Mode point d'accès du boîtier, découverte auto de l'IP, suppression locale automatique, mode
« via l'app kDrive », partage/redimensionnement, CR3, signature Developer ID / notarisation.

### Dépendances
macOS 14+, Xcode (XCTest), boîtier en infrastructure avec CCAPI activée, autorisation
« Réseau local » au premier lancement (macOS 15).

## Feature 2 — Visages (après la v1)

- Analyse en tâche de fond des originaux locaux : Vision détecte les visages, un modèle Core ML
  d'empreinte faciale (open source, licence compatible usage perso) calcule un vecteur par visage.
- Regroupement par similarité ; l'utilisateur nomme un groupe une fois, l'app propose ensuite le nom.
- Filtre « Personne » dans la galerie, noms affichés en plein écran.
- Noms, empreintes et cadres **uniquement** dans une base locale
  (`~/Library/Application Support/RP Sync`). Rien de lié aux visages sur kDrive ni dans les fichiers.

## Feature 3 — Connexion USB-C (Android et macOS) — validée 2026-12-06

**Problème.** Le Wi-Fi du boîtier est lent ou instable (essai du 2026-12-06 : vignette 0,3 s puis 28 s,
aperçu interrompu) et exige le bon réseau. Un câble USB-C est plus rapide et toujours disponible.

**User story.** En tant que propriétaire du RP, je branche l'appareil en USB-C au Mac ou au téléphone,
et j'ai la même galerie, la même copie des originaux et le même backup kDrive qu'en Wi-Fi.

**Faits établis.** En USB, le RP parle PTP (déjà utilisé : `SetCCAPIMode`, opcode `0x91AF`). PTP
standard : `GetObjectHandles`, `GetObjectInfo` (nom, taille, date de capture), `GetThumb`, `GetObject`,
`GetPartialObject` (reprise). Une seule transaction PTP à la fois. Pas d'équivalent de `?kind=display`.

### Critères d'acceptation (proposés)
- [x] Boîtier branché en USB-C → « Connecté en USB — Canon EOS RP », sans réglage ; débranché → retour au
      Wi-Fi s'il est configuré, sinon « Hors connexion ». USB prioritaire si les deux sont disponibles.
- [ ] Galerie, plein écran, copie, backup : comportement identique au Wi-Fi.
- [x] Une photo vue en USB puis en Wi-Fi (ou l'inverse) reste **la même** photo : même clé, pas de doublon,
      pas de re-téléchargement ni de re-upload.
- [ ] Aperçu plein écran en USB : vignette PTP agrandie (décision 2026-12-06), pour tous les formats.
- [x] Copie reprise après débranchement (`GetPartialObject` depuis la taille du `.part`).
- [x] Toujours en lecture seule sur la carte : aucune suppression ni écriture d'objet.
- [ ] Android : demande d'autorisation USB du système une seule fois (appareil mémorisé).

### Architecture (proposée)
- Abstraction `CameraTransport` (lister, info, vignette, aperçu, télécharger avec reprise) ; `CcapiTransport`
  = code actuel ; `PtpTransport` par plateforme. Le scheduler reste la file unique (plafond 1 en USB).
- **Clé indépendante du transport** : chemin carte normalisé `sd/100CANON/IMG_4739.JPG` + taille + date
  normalisée `YYYY-MM-DDTHH:MM:SS`. Changement de `PhotoKey.final` → migration des index existants
  (Android et Mac), testée.
- macOS : `ImageCaptureCore` (`ICDeviceBrowser`, `ICCameraDevice`, `requestReadDataFromFile` pour la
  reprise) ; il faut empêcher Transfert d'images/Photos de s'ouvrir sur le boîtier.
- Android : `android.mtp.MtpDevice` (USB Host, `getPartialObject64`), filtre USB dans le manifeste.

### Clé commune (contrat Android ↔ macOS, identique au bit près) — v2 après revue Android (d811d46)
- `cardPath` normalisé : chemin relatif à la carte, sans préfixe de transport ; `DCIM/` retiré **seulement en
  tête** du chemin dans la carte (MISC/… garde son chemin) ; nom de la carte en minuscules ; casse des dossiers et
  fichiers **inchangée** (non normalisée tant qu'on n'a pas prouvé qu'elle diffère entre CCAPI et PTP).
  CCAPI `/ccapi/ver100/contents/sd/100CANON/IMG_4739.JPG` → `sd/100CANON/IMG_4739.JPG` ;
  PTP 1er stockage + `DCIM/100CANON/IMG_4739.JPG` → `sd/100CANON/IMG_4739.JPG`.
- Stockages PTP : triés par StorageID croissant → `sd`, puis `sd2`… (le RP n'en a qu'un).
- Taille : CCAPI `filesize` ; PTP `ObjectCompressedSize`, et si elle vaut `0xFFFFFFFF`, la propriété
  `ObjectSize` (0xDC04, 64 bits). Écrite en décimal sans zéros de tête.
- Date (**v3, 2026-12-06**) : CCAPI `lastmodifieddate` (RFC 1123, heure telle qu'écrite, « GMT » ignoré) ;
  PTP **`ModificationDate`** (jamais `CaptureDate` : ±1 s d'écart sur 29/53 fichiers, vérifié en USB) ; tronquée à
  `YYYYMMDDThhmmss` (dixièmes et `Z`/`±hhmm` ignorés). Les deux → `YYYY-MM-DDTHH:MM:SS`.
- Clé : `"k:"` + hex minuscule des 16 premiers octets de SHA-256(UTF-8 de `normPath|size|normDate`), sans espace.
  Provisoire : `"p:"` + même hachage de `normPath`.
- **Vérifié le 2026-12-06** (hardware-notes) : note, protection et rotation sur le boîtier ne changent ni la taille
  ni `lastmodifieddate` ; `lastmodifieddate` = heure EXIF de prise de vue. La date reste donc dans la clé.
- **Vérifié en USB le 2026-12-06** : `ModificationDate` PTP = `lastmodifieddate` CCAPI (5/5) ; casse et tailles
  identiques. Reste : MP4 > 4 Go (aucun sur la carte).
- Migration : chaque ligne est recalculée et fusionnée (état le plus avancé gagne), cache renommé,
  `remotePath`/état conservés.

### Questions ouvertes
1. ~~Le boîtier coupe-t-il le Wi-Fi quand l'USB est branché ?~~ Oui (vérifié 2026-12-06) : USB et Wi-Fi s'excluent.

### Plan (proposé, ≤ 200 lignes par tâche, test d'abord)
16. [x] Clé indépendante du transport + migration de l'index macOS — tests (Android : session « rp sync »).
17. [x] `CameraTransport` + adaptation `CcapiClient` (sans changement de comportement) — tests existants verts.
18. [x] macOS `PtpTransport` : liste, infos, vignette, copie avec reprise — tests sur faux appareil (adaptateur ImageCaptureCore : tâche 19).
19. [x] macOS : adaptateur ImageCaptureCore, bascule USB/Wi-Fi (USB prioritaire, ordonnanceur séparé), « Connecté en USB » ; envoi WebDAV qui adopte un fichier de même taille déjà présent (pas de doublon entre clients).
20. Android (session « rp sync ») : clé commune + migration Room, `PtpTransport` (MtpDevice), autorisation USB.
21. Validation sur le RP réel en USB-C (Mac : fait 2026-12-06, voir hardware-notes ; téléphone : session Android), mise à jour de `hardware-notes.md`.

## Feature 4 — Photos sur kDrive dans le client macOS — livrée et vérifiée sur le vrai kDrive le 2026-12-06

**User story.** En tant que propriétaire du RP, je veux parcourir depuis le Mac les photos déjà sauvegardées
sur kDrive, même celles qui ne sont plus sur la carte, sans ouvrir le navigateur.

**Décisions (utilisateur, 2026-12-06).** Onglet séparé « Appareil photo | kDrive ». Vignettes par WebDAV :
lecture des ~64 premiers Ko d'un JPG (`Range`) pour en extraire la vignette EXIF intégrée ; pas d'API REST.

### Critères d'acceptation
- [ ] Sélecteur « Appareil photo | kDrive » dans la barre d'outils ; kDrive grisé si non configuré.
- [ ] Vue kDrive : tous les fichiers de `{racine}/EOS RP/{YYYY}/{YYYY-MM-DD}/`, grille groupée par jour
      (même présentation), y compris ceux qui ne sont plus sur la carte.
- [ ] Vignettes JPG : `GET` avec `Range: bytes=0-65535`, vignette EXIF intégrée ; si absente, icône.
      CR3 et vidéos : icône (pas de téléchargement complet pour une vignette).
- [ ] Plein écran : fichier complet téléchargé une fois puis en cache ; ← → et Échap comme la galerie.
- [ ] Hors connexion : dernière liste et vignettes en cache affichées, avec « Liste du <date> ».
- [ ] Lecture seule sur kDrive : uniquement PROPFIND et GET (aucun PUT, MOVE ni DELETE depuis cette vue).
- [ ] Erreurs en clair (identifiants refusés, kDrive injoignable), pas de code HTTP affiché.

### Plan (≤ 200 lignes par tâche, test d'abord)
22. [x] WebDAV : `list` (PROPFIND Depth 1, analyse XML multistatus) et `get` avec `Range` — tests `URLProtocol`.
23. [x] Vignette EXIF depuis le début d'un JPG (ImageIO) — test sur `docs/ccapi-samples/binary/IMG_4739.JPG`.
24. [x] `RemoteLibrary` : parcours année/jour, cache disque de la liste et des images — tests.
25. [x] Interface : sélecteur, grille kDrive, plein écran (source d'images commune galerie/kDrive).

## Plan v1

### Architecture
- Paquet SwiftPM `macos/` (ouvrable dans Xcode) :
  - `RPSyncCore` (bibliothèque, sans UI) : JSON CCAPI, scheduler, client CCAPI, domaine, index,
    téléchargement, WebDAV, Trousseau. Testé par `RPSyncCoreTests` (XCTest).
  - `RPSyncApp` (exécutable SwiftUI) : fenêtres, galerie, plein écran, réglages, état.
- Concurrence : `actor` Swift pour le scheduler et la connexion ; `URLSession` (client dédié au
  boîtier, timeouts courts) ; tests réseau par `URLProtocol` simulé.
- Index : SQLite système (`libsqlite3`, sans dépendance) dans Application Support.
- Cache : `~/Library/Caches/RP Sync/{thumb,display}`.
- `.app` : `macos/scripts/bundle.sh` (Info.plist : ATS local, `NSLocalNetworkUsageDescription`),
  signature ad hoc.
- Logique portée d'Android, comportement identique : `CcapiJson`, `ConcurrencyController`,
  `CameraRequestScheduler`, `PhotoStateMachine`, `PhotoKey`, `RemotePathPlanner`.

### Tâches (≤ 200 lignes, un commit chacune, test d'abord)
1. [x] Squelette SwiftPM + Info.plist + `bundle.sh` + fenêtre vide.
2. [x] `CcapiJson` (chemins, findLong/findString, clés vérifiées) — tests sur `docs/ccapi-samples`.
3. [x] Domaine : `PhotoStateMachine`, `PhotoKey`, `MediaTypes`, `RemotePathPlanner` — tests.
4. [x] `ConcurrencyController` (montée, plateau, recul, plancher 250 ms) — tests.
5. [x] `CameraRequestScheduler` (priorités, 3 classes, annulation, retry, disjoncteur) — tests.
6. [x] `CcapiClient` — 6a lecture (ping, discover, listDir, info, variant, displayOrFallback, GET
       seulement) ; 6b téléchargement (Range, troncature si 200) — tests `URLProtocol`.
7. [x] Index SQLite des photos (`PhotoRecord`, `PhotoIndex`, `PhotoKey.sortableDate`) — tests.
8. [x] Connexion (backoff, keep-alive 20 s, perte : disjoncteur 1 min ou 2 keep-alive ratés) — tests avec horloge injectée.
9. [x] Galerie : indexation incrémentale de la carte, cache disque vignettes/aperçus (annulation hors écran), grille par jour.
10. [x] Plein écran : aperçu, fallback MP4, flèches ← → / clavier, backup suspendu, voisins préchargés.
11. [x] Téléchargement : `.part`, contrôle de taille, renommage, reprise, jamais d'écrasement — tests ; bouton « Copier sur ce Mac » en plein écran.
12. [x] Trousseau + écran Réglages (IP, kDrive, mode) ; validation en clair, reconnexion au changement d'adresse.
13. [x] Client WebDAV (MKCOL, PUT sans écrasement, PROPFIND) — tests `URLProtocol` (absence de chunked à confirmer sur kDrive réel, tâche 15).
14. [x] File de backup + écran d'état (progression, échecs, réessayer, arrêt sur erreur fatale).
15. [ ] Validation sur le boîtier réel + kDrive, mise à jour de `hardware-notes.md`.
