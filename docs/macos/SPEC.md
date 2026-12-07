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

## Feature 5 — Parité avec Android 0.5 : recherche de l'appareil, retouches, baguette, signature

**Contexte (2026-12-07).** Android a ajouté du 2026-12-06 au 07 :
- la recherche de l'appareil sur le réseau ;
- la baguette (AutoTone), avec des versions `{nom}_auto.jpg` envoyées sur kDrive ;
- une signature de retouche (JSON v1, « prévu pour le Mac ») et un apprentissage par type de scène.

Le Mac a encore l'adresse `192.168.0.244` alors que l'appareil répond au `192.168.1.10`. Son onglet kDrive
montre les `_auto.jpg` comme des photos à part.

**Décision (utilisateur, 2026-12-07).** Les quatre parties sont reprises dans cet ordre :
recherche → retouches lues → baguette → signature et apprentissage.

**User story.** En tant que propriétaire du RP, je veux que le Mac trouve l'appareil seul, montre les retouches
faites sur le téléphone et sache en faire de pareilles, avec ma signature commune aux deux appareils.

### Critères d'acceptation — recherche de l'appareil
- [ ] Ordre des essais : adresse saisie (si renseignée), puis dernière adresse qui a répondu sur ce sous-réseau
      (mémorisée par sous-réseau, puisque le BSSID demande la localisation sur macOS), puis balayage du /24 de chaque
      interface IPv4 active hors boucle locale.
- [ ] Balayage : connexion TCP au port 8080, 64 en parallèle, 400 ms chacune ; `GET /ccapi` seulement sur les ports
      ouverts ; le premier hôte (ordre croissant) qui répond en CCAPI est retenu. Au plus un balayage par 30 s.
- [ ] Différence voulue avec Android : une adresse saisie qui ne répond pas n'empêche pas le balayage, car l'IP
      change d'un Wi-Fi à l'autre. L'adresse trouvée est affichée (« Trouvé au 192.168.1.10 ») ; la saisie
      devient facultative (« Automatique » si vide).
- [ ] Lecture seule : uniquement des connexions TCP et `GET /ccapi`.

### Critères d'acceptation — retouches lues depuis kDrive
- [x] Dans un dossier jour, `{base}_auto.jpg` / `{base}_sig.jpg` (Android 0.6) / `{base}_lc.jpg` (export LightCraft,
      décision 2026-12-07) et leurs `_N` (insensible à la casse de l'extension) sont des
      versions de l'original `{base}.*` du même dossier, et non des photos à part. Un `_auto` sans original
      reste affiché seul.
- [ ] Grille (kDrive, et appareil photo pour les photos sauvegardées) : badge « baguette » quand une version existe.
- [ ] Plein écran : sélecteur « Original | Retouchée » (plusieurs : « Retouchée 2 »…) ; ← → passent d'une photo à
      l'autre, pas d'une version à l'autre.

### Critères d'acceptation — baguette (JPEG seulement)
- [ ] Même calcul qu'Android (`AutoTone` : percentiles, gamma, S, épaule, une LUT pour les trois canaux) ; mêmes
      préréglages Auto, Doux, Ombres, Contraste ; ◀ ▶ de ±0,15 IL bornés à ±1.
- [ ] Équivalence vérifiée par des vecteurs de référence partagés `docs/shared/autotone-golden.json` (entrées
      déterministes, LUT attendues), produits par le Mac et vérifiés par un test Android ; écart toléré ≤ 1 niveau.
- [ ] Courbe calculée sur l'aperçu affiché, appliquée telle quelle à l'original pleine résolution, pris sur
      l'appareil ou sinon sur kDrive. JPEG qualité 92, EXIF recopiés. Envoyé en `{base}_auto.jpg` dans le dossier
      jour, sans jamais écraser (`If-None-Match: *`, suffixe `_N` si pris).
- [ ] Original jamais modifié ; aucun DELETE ; le fichier temporaire est effacé après l'envoi, succès ou échec.
- [ ] Panneau en plein écran : préréglages, ◀ ▶, Avant/Après, « Enregistrer sur kDrive ». Pour un CR3 ou une vidéo,
      le bouton est absent.

### Critères d'acceptation — signature et apprentissage
- [ ] `Signature`, `Offset`, `Features`, `Learner` portés à l'identique, avec les mêmes tests qu'Android.
- [ ] Format v1 (`SignatureCodec`) ; une version inconnue est refusée.
- [ ] Fichier partagé sur kDrive : `{racine}/EOS RP/.rpsync/signature.json` (**proposé à la session Android le
      2026-12-07, réponse attendue**). Écriture avec `If-Match: <ETag>`, ou `If-None-Match: *` à la création.
      Sur un 412 : relire, réappliquer, réessayer une fois.
- [ ] Écarts par photo et exemples d'apprentissage locaux au Mac (SQLite) ; mesures de scène prises sur la vignette.
- [ ] La baguette part de la signature + écart ; elle propose la suggestion du Learner (« Suggestion : +0,30 IL ») et la
      tendance globale (« Adopter dans la signature »). Rien n'est appliqué sans clic.

### Hors périmètre
Signature appliquée automatiquement à l'affichage de toutes les photos ; visages (Feature 2) ; partage.

### Plan (≤ 200 lignes par tâche, test d'abord)
26. [x] `CameraLocator` pur : ordre des candidats, hôtes du /24, balayage parallèle (faux connect/confirm) — tests.
27. [x] Branchement : dernière adresse par sous-réseau, saisie facultative, adresse trouvée affichée — tests.
28. [x] `RemoteListing` : versions `_auto` rattachées à l'original ; badge et sélecteur de version — tests.
29. [x] `AutoTone` Swift + tests portés + `docs/shared/autotone-golden.json` — tests.
30. [x] Rendu pleine résolution : LUT sur CGImage, JPEG 92, EXIF recopiés (ImageIO) — test sur IMG_4739.JPG.
31. [x] `Wand.save` : original (appareil, sinon kDrive), PUT sans écrasement `_auto`, temporaire effacé — tests FakeDav.
32. [x] Interface baguette en plein écran.
33. [x] `Signature`/`SignatureCodec`/`Features`/`Learner` Swift + tests portés.
34. [x] Signature sur kDrive (ETag) + écarts et exemples en SQLite (schéma v3) + suggestion et tendance dans le panneau.
35. [ ] Validation réelle : retouches du téléphone rattachées (fait 2026-12-07, 7/7) ; reste à faire : appareil trouvé au 192.168.1.10, `_auto` du Mac visible sur le téléphone, signature lue des deux côtés.

## Feature 6 — Signature appliquée partout (alignement sur Android 0.6) — PROPOSÉE, à valider

**Contexte (2026-12-07).** Android 0.6 a remplacé la baguette ponctuelle par une signature appliquée par défaut :
- en plein écran, dans les vignettes de la galerie et au partage ;
- avec une bascule Signature/Original et un panneau « Ajuster » où l'écart s'enregistre aussitôt ;
- avec une suggestion, des versions `{nom}_sig.jpg` et un écran « Ma signature » (9 photos avant/après,
  curseurs, interrupteur).

Voir `docs/android/reponse-macos-2026-12-06.md`. Le Mac lit déjà les `_sig` et leur libellé EXIF (2026-12-07),
mais garde le modèle de la baguette.

**User story.** En tant que photographe, je veux voir mes photos avec ma signature sur le Mac comme sur le téléphone,
et régler une photo ou ma signature d'un côté pour retrouver le même rendu de l'autre.

### Décisions à prendre (utilisateur)
1. Signature appliquée par défaut aux vignettes et au plein écran sur le Mac ? Proposé : oui, avec la bascule
   « Signature | Original » dans la barre d'outils, mémorisée.
2. Écarts par photo partagés entre le téléphone et le Mac ? Aujourd'hui, chacun garde les siens. Proposé : plus tard,
   avec un fichier `.rpsync/offsets.json` par jour, à convenir avec Android.
3. Quand le téléphone écrira-t-il `signature.json` ? C'est une condition pour que la signature soit vraiment commune.

### Critères d'acceptation (si 1 = oui)
- [ ] Les JPEG (appareil et kDrive) s'affichent avec signature + écart, en vignette et en plein écran. La courbe
      est mesurée sur l'image affichée, comme sur Android.
- [ ] Le rendu est calculé en mémoire et mis en cache par photo et par réglage ; le défilement reste fluide
      (pas de recalcul pendant le défilement). CR3 et vidéos ne sont pas modifiés.
- [ ] Bascule « Signature | Original » globale.
- [ ] Le panneau « Ajuster » remplace « Baguette » : ◀ ▶ IL et contraste en écart, enregistré aussitôt comme
      exemple d'apprentissage, « Réinitialiser », suggestion, puis « Enregistrer cette version sur kDrive ».
      La version est envoyée en `{nom}_sig.jpg`, avec l'EXIF `ImageDescription` au format Android.
- [ ] Écran « Ma signature » (Réglages) : 9 photos récentes avant/après, préréglage de départ, curseurs
      (force, contraste, retenue des clairs), interrupteur. Écrit dans `signature.json` (ETag).
- [ ] Proposition d'adopter une tendance dans la signature, aussi en bandeau dans la galerie.
- [ ] Les vecteurs de référence AutoTone restent identiques ; le test croisé Android est vert.

### Plan (≤ 200 lignes par tâche, test d'abord)
36. [ ] `SignatureRenderer` : rendu signature + écart d'une image, cache mémoire par (photo, réglages) — tests.
37. [ ] Vignettes et plein écran rendus avec la signature ; bascule Signature/Original.
38. [ ] Panneau « Ajuster » (remplace la baguette) ; versions `_sig.jpg`.
39. [ ] Écran « Ma signature » et bandeau de tendance.
40. [ ] Validation avec le téléphone : même photo, même rendu des deux côtés (écart ≤ 1 niveau sur la LUT).

## Feature 7 — Signature apprise de paires original / retouchée (Mac) — spec à valider

**Contexte (2026-12-07).** La signature n'a que 4 réglages de lumière (force, IL, contraste, retenue des clairs),
appliqués de la même façon aux trois couleurs. Pour la peaufiner, l'utilisateur veut plus de contrôle, ou des exemples
« original / retouchée » faits avec un autre programme (« type Photocraft »). Le Mac fait le gros calcul ; le résultat
passe par `signature.json` et les exemples, donc le téléphone en profite.

**Décision (utilisateur, 2026-12-07).** D'accord sur l'approche : les paires et la mesure d'écart d'abord, puis le
modèle enrichi d'après ce que les mesures montrent.

**User story.** En tant que photographe, je donne au Mac des paires de photos retouchées avec mon programme habituel ;
il en tire des réglages de signature. Il me montre ce qu'il reproduit et ce qu'il ne peut pas reproduire.

**Décision (utilisateur, 2026-12-07) : LightCraft (suite ArtCraft).**
- Les photos de kDrive sont synchronisées sur le Mac par l'app kDrive, et LightCraft travaille sur ce dossier.
- Les exports se font dans le dossier du jour, en `{base}_lc.jpg`.
- Les `.xmp` écrits à côté des photos sont masqués par RP Sync (Mac fait ; Android prévenu).
- Piste privilégiée : lire les réglages `crs:` des `.xmp` (valeurs réelles) plutôt que les deviner. Format à vérifier
  sur un vrai fichier.

### Questions ouvertes (utilisateur)
1. ~~Quel programme exactement ?~~ LightCraft. Reste à voir : l'EXIF est-il conservé à l'export ? Que contiennent ses `.xmp` ? Exporte-t-il en JPEG avec les EXIF conservés ? Exporte-t-il une LUT `.cube` ?
2. Combien de paires ? Une vingtaine sur des scènes variées suffit pour commencer.
3. Où les déposer ? Par défaut, un dossier choisi sur le Mac. Sinon `{racine}/EOS RP/.rpsync/exemples/` sur kDrive.

### Critères d'acceptation
- [ ] **Paires.** Dans le dossier choisi, original et retouchée sont associés par nom de base
      (`IMG_4739.JPG` ↔ `IMG_4739*.jpg`), sinon par `DateTimeOriginal` EXIF + modèle d'appareil. Les fichiers sans
      partenaire sont listés à part. Le dossier est lu, jamais modifié.
- [ ] **Alignement.** Les deux images sont réduites (côté long 512 px). Si les cadrages diffèrent (recadrage,
      redressement), un recalage Vision (`VNHomographicImageRegistrationRequest`) est fait. Si le recalage échoue ou
      couvre moins de 60 % de l'image, la paire est écartée avec la raison.
- [ ] **Ajustement.** Pour chaque paire, le Mac cherche les réglages AutoTone (force, IL, contraste, retenue des clairs)
      qui minimisent l'écart de luminance entre AutoTone(original) et la retouche : recherche grossière puis affinage.
      C'est déterministe, et un test retrouve les réglages qui ont servi à fabriquer une retouche synthétique.
- [ ] **Mesure honnête.** Par paire : écart restant en luminance et en couleur (ΔE moyen approché), et une catégorie :
      « reproduite », « couleur non reproduite » (l'écart vient des canaux, pas de la luminance) ou « retouche locale
      probable » (écart concentré dans des zones). Affichage : original, retouche, reproduction.
- [ ] **Apprentissage.** Chaque paire reproduite devient un exemple (`Features` de l'original + écart par rapport à la
      signature), marqué « paire », dans la table `tones`. La tendance globale est proposée par le Learner existant ;
      l'utilisateur choisit « Adopter dans ma signature », puis écriture de `signature.json`.
- [ ] **Bilan.** Il chiffre ce que le modèle actuel ne peut pas exprimer (part de paires « couleur non reproduite »,
      écart moyen restant). Ce bilan décide de l'étape suivante.
- [ ] **Confidentialité.** Rien n'est envoyé ailleurs que sur le kDrive de l'utilisateur : ni les paires, ni les mesures.

### Étape suivante (spec séparée, une fois le bilan fait, à convenir avec Android)
- Modèle enrichi, identique au pixel près sur les deux appareils : température et teinte, saturation et vibrance,
  noirs et blancs, ombres et hautes lumières, teinte des ombres et des hautes lumières. Les vecteurs de référence
  partagés sont étendus.
- Et/ou un « look » LUT 3D `.cube` (17³) appliqué après la signature : ajusté sur les paires, ou importé si le programme
  sait l'exporter ; partagé dans `.rpsync/look.cube`.

### Plan (≤ 200 lignes par tâche, test d'abord)
41. [ ] `PairFinder` : association par nom puis par EXIF ; non appariés listés — tests.
42. [ ] `PairAligner` : réduction, recalage Vision, refus motivé — test sur IMG_4739 recadrée et légèrement tournée.
43. [ ] `ToneFit` : réglages AutoTone qui reproduisent une retouche — test sur une retouche synthétique.
44. [ ] `FitReport` : écarts luminance et couleur, catégorie par paire, bilan — tests.
45. [ ] Exemples « paire » dans `tones`, proposition de tendance — tests.
46. [ ] Fenêtre « Apprendre de mes retouches » : choix du dossier, liste des paires (trois images, écart), adoption.

## Feature 8 — « Ouvrir dans LightCraft » depuis RP Sync, avec retour automatique sur kDrive

**Contexte (2026-12-07).** LightCraft 0.22 n'arrive pas à ouvrir les photos du dossier kDrive, alors qu'elles sont
dites « dispo en local ». En réalité, Lite Sync ne laisse que des fichiers vides (0 bloc ; la lecture rend des zéros ;
une ancienne extension LiteSync attend un redémarrage). Par ailleurs, LightCraft ne déclare aucun type de document,
donc « Ouvrir avec » ne marche pas. Il accepte en revanche les fichiers déposés sur sa fenêtre et un dossier d'import
automatique (`prefs.json` : `import.autoFolder`).

**Décisions (utilisateur, 2026-12-07).** Passage par un dossier surveillé. Retour automatique : les `_lc.jpg` exportés
dans ce dossier sont envoyés par RP Sync sur kDrive.

**User story.** Je sélectionne une ou plusieurs photos dans RP Sync (appareil ou kDrive) et je les ouvre dans
LightCraft. Mes exports reviennent seuls sur kDrive, à côté de l'original.

### Critères d'acceptation
- [ ] **Sélection.** Sélection multiple dans les grilles (⌘-clic, ⇧-clic, Échap pour vider). Bouton « Ouvrir dans
      LightCraft (N) » dans la barre d'outils, et aussi en plein écran pour la photo affichée.
- [ ] **Copie aller.** Chaque original est pris sur l'appareil s'il est connecté, sinon sur kDrive. Il est écrit dans
      `~/Pictures/RP Sync → LightCraft/{YYYY-MM-DD}/{nom}` via `.part` puis renommage. Un fichier déjà présent avec la
      même taille est gardé, sans nouvelle copie ; jamais d'écrasement. LightCraft est ensuite mis au premier plan.
      Ces copies restent sur le Mac : LightCraft les référence sur place. C'est une exception voulue à « aucune
      copie », faite seulement à la demande.
- [ ] **Premier usage.** Une notice explique comment déclarer ce dossier comme import automatique dans LightCraft,
      avec un bouton « Copier le chemin ». RP Sync ne modifie pas les réglages de LightCraft.
- [ ] **Retour.** Les fichiers `{base}_lc.jpg` et `{base}_lc_N.jpg` de ce dossier sont surveillés (lecture toutes les
      10 s, seulement les fichiers stables depuis 5 s). Chacun est envoyé dans `{racine}/EOS RP/{YYYY}/{jour}/`, le
      jour étant le nom du dossier parent.
- [ ] **Sans écrasement ni doublon.** Envoi avec `If-None-Match: *`. Un fichier de même taille déjà présent sur
      kDrive est adopté ; sinon suffixe `_N`. Les envois déjà faits sont mémorisés (chemin + taille + date). Rien n'est
      jamais supprimé, ni sur le Mac ni sur kDrive.
- [ ] **Après l'envoi.** La liste kDrive est relue, et la version « LightCraft » apparaît (Feature 5).
- [ ] **En cas de problème.** kDrive non configuré ou injoignable : le fichier reste en attente et est réessayé, avec
      un message en clair.

### Plan (≤ 200 lignes par tâche, test d'abord)
47. [x] `LightCraftHandoff.copy` : chemin, copie `.part`, adoption si même taille — tests.
48. [x] `LightCraftReturn.scan` : repérage des `_lc`, stabilité, envoi, mémoire des envois — tests FakeDav.
49. [x] Interface : sélection multiple, boutons, notice de premier usage, surveillance du retour.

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
