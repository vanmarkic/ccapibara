# Constats sur le matériel réel

Chaque ligne indique sa source. « Vérifié » = observé sur le boîtier / téléphone de l'utilisateur.

| Date | Constat | Source |
|---|---|---|
| 2026-12-05 | Mode Wi-Fi « connexion smartphone » (point d'accès du boîtier) : le boîtier est en `192.168.1.2`, le téléphone reçoit `192.168.1.10/24`, passerelle par défaut = `192.168.1.2` (= boîtier). | Vérifié (écran du boîtier + sonde 0.1.0) |
| 2026-12-05 | Sur ce Wi-Fi, Android annonce `NET_CAPABILITY_INTERNET=true` mais `VALIDATED=false`. Le réseau Internet doit donc être choisi sur `VALIDATED`, pas sur `INTERNET`. | Vérifié (sonde 0.1.0, Fairphone 6) |
| 2026-12-05 | Le menu des fonctions Wi-Fi du RP montre 4 entrées (smartphone, ordinateur/EOS Utility, imprimante, Web service) et aucune entrée CCAPI visible. | Vérifié (photo). Interprétation (activation CCAPI absente ?) NON vérifiée. |
| 2026-12-05 | Firmware boîtier 1.6.0 (objectif 1.0.0). | Vérifié (photo du menu Firmware) |
| 2026-12-05 | Mode « connexion smartphone » : `192.168.1.2:8080` → ConnectException immédiate (connexion refusée : hôte joignable, aucun service sur 8080). Le serveur CCAPI ne tourne pas dans ce mode / cet état. | Vérifié (sonde 0.1.1) |
| 2026-12-05 | Mode infrastructure (boîtier sur Wi-Fi de la box) : IP `192.168.0.244`, port PTP/IP 15740 ouvert (EOS Utility fonctionne), port 8080 fermé. CCAPI non activée (menu Wi-Fi ne montre que smartphone/ordi/imprimante, pas de « service Web » ni « CCAPI »). | Vérifié (nc + arp depuis Mac) |
| 2026-12-05 | Inscription au programme développeur Canon : en attente. L'activation CCAPI (outil USB Canon) est le bloqueur. | Déclaratif (utilisateur) |
| 2026-12-05 | CCAPI activée via PTP/USB (`SetCCAPIMode(1)`, opcode `0x91AF`). Menu « Camera Control API » visible dans Wi-Fi. Réversible (`SetCCAPIMode(0)`). | Vérifié (script pyusb + menu boîtier) |
| 2026-12-05 | CCAPI v1.0 uniquement (`ver100`). Discovery renvoie ~40 endpoints. Pas de `ver110`. | Vérifié (GET /ccapi) |
| 2026-12-05 | Mode infrastructure : CCAPI écoute sur `192.168.0.244:8080`. Latences typiques : deviceinfo 14 ms, battery 15 ms, storage 20 ms, file info 23 ms, thumbnail 36 ms (11 Ko), display 154 ms (254 Ko), original 937 ms (3.3 Mo JPG). | Vérifié (curl depuis Mac, Wi-Fi 2.4 GHz) |
| 2026-12-05 | `?kind=number` retourne `{"contentsnumber":N,"pagenumber":P}`. Avec 41 fichiers, `pagenumber=1` (pas de pagination nécessaire). | Vérifié (GET contents/sd/100CANON?kind=number) |
| 2026-12-05 | `?kind=info` retourne `filesize`, `protect`, `archive`, `rotate`, `rating`, `lastmodifieddate` (format RFC 1123), `playtime` (null pour JPG). | Vérifié (GET ...IMG_4739.JPG?kind=info) |
| 2026-12-05 | Listing de dossier : `{"url":["http://…/MVI_4737.MP4","http://…/IMG_4739.JPG",…]}`. URLs absolues avec IP:port. | Vérifié (GET contents/sd/100CANON) |
| 2026-12-05 | Event polling retourne `{}` quand rien n'a changé. Event monitoring est chunked (binaire). | Vérifié (GET event/polling, event/monitoring) |
| 2026-12-05 | Typo Canon : `"munufacturer"` au lieu de `"manufacturer"` dans deviceinformation. | Vérifié (GET deviceinformation) |

## Client macOS — 2026-12-06 (EOS RP en infrastructure, 192.168.0.244:8080)

Validé par `RPSYNC_CAMERA=192.168.0.244:8080 swift test --filter HardwareTests` (GET uniquement) :
- ping 3,0 s, découverte 2,1 s, modèle « Canon EOS RP », racine `/ccapi/ver100/contents` ;
- indexation incrémentale : 53 fichiers en 1,0 s ; réindexation sans changement 156 ms (`?kind=number`) ;
- `?kind=info` IMG_4739.JPG : 3 372 215 o, `lastmodifieddate` « Sat, 05 Dec 2026 00:25:38 GMT » → jour 2026-12-05 ;
- vignette 296 ms.

Non validé (lien Wi-Fi du boîtier dégradé pendant l'essai) : aperçu `display` interrompu après 10 Ko
en 40 s, vignette passée de 0,3 s à 28 s ; la box répondait normalement (0 % de perte, 16 ms).
Le Mac captait à –81/–83 dBm. À refaire boîtier près de la box : display, repli MP4, original, reprise Range.

Piège réseau rencontré : boîtier affichant 192.168.1.2 (« attribution auto ») = point d'accès du boîtier ou
autre Wi-Fi, pas le réseau du Mac (192.168.0.x). L'app l'explique désormais (`NetworkHint`).

### Clé de photo — stabilité de `?kind=info` (2026-12-06, CCAPI Wi-Fi, firmware 1.6.0)

| Fichier | Action sur le boîtier | `filesize` | `lastmodifieddate` | Statut |
|---|---|---|---|---|
| IMG_4739.JPG | avant | 3372215 | Sat, 05 Dec 2026 00:25:38 GMT | Vérifié |
| IMG_4739.JPG | note 5 étoiles | 3372215 | inchangée | Vérifié (`rating` 5) |
| IMG_4739.JPG | + protection + rotation | 3372215 | inchangée | Vérifié (`protect` enable, `rotate` 270) |
| IMG_4780.JPG | note 5 (écrite dans le XMP du fichier) | — | 23:48:42 = EXIF `DateTimeOriginal` | Vérifié |

Conclusions : note, protection et rotation ne changent ni la taille ni `lastmodifieddate` → la clé peut garder
taille + date. `lastmodifieddate` = heure locale de prise de vue suffixée « GMT » sans conversion (comparée à
l'EXIF de IMG_4780). Non vérifié : `CaptureDate` PTP du même fichier, taille PTP d'un MP4 > 4 Go, casse des noms en PTP.

### USB-C (PTP via ImageCaptureCore, Mac) — 2026-12-06
- Le Mac voit « Canon Digital Camera » (04a9:32e2), USB 2.0 480 Mbit/s ; ImageCaptureCore ouvre la session sans
  autorisation ni ouverture automatique de Photos. Catalogue : 53 fichiers dans `DCIM/100CANON` (pas de niveau
  « stockage » visible dans l'arborescence ImageCaptureCore). Casse des noms et tailles identiques au Wi-Fi.
- Débits : vignette 6,7 Ko en 76 ms ; lecture d'une plage de 64 Ko en 9 ms ; fichier de 3,3 Mo en 143 ms (23,5 Mo/s).
- **Dates** : `ModificationDate` PTP (formatée dans le fuseau du Mac) = `lastmodifieddate` CCAPI pour 5/5 fichiers
  comparés ; `CaptureDate` en diffère de ±1 s pour 29/53 fichiers. → La clé doit utiliser `ModificationDate`.
- **USB et Wi-Fi s'excluent** : avec une session USB ouverte, la CCAPI ne répond plus (le boîtier reste sur le
  réseau, port 8080 fermé) ; le boîtier s'est éteint seul après la session.
- **App macOS en USB, bout en bout (2026-12-06)** : boîtier branché, mode kDrive. 53 originaux copiés dans
  `~/Pictures/EOS RP/{jour}/` (147 Mo, tailles = carte, aucun `.part` restant) en ~25 s, puis 53 photos VERIFIED
  sur kDrive en ~10 s **sans aucun envoi** : les fichiers déjà envoyés par l'app Android (même chemin, même taille)
  sont adoptés ; aucun doublon `_1`. Clé USB = clé Wi-Fi (`k:cc2befb4…` pour IMG_4739).
| 2026-12-06 | L'appareil affiche « Waiting to connect · http://192.168.1.10:8080/ccapi ». Correction d'après les journaux : il est sur le Wi-Fi de la MAISON (mode infrastructure), et non en point d'accès. Téléphone 192.168.1.9, passerelle 192.168.1.1 (box), Wi-Fi validé avec Internet. Le balayage du /24 de la 0.4.1 l'a trouvé en 2 s. | Vérifié (photo + journaux de l'app) |
| 2026-12-06 | Sur ce Wi-Fi validé, ConnectivityManager.requestNetwork(Wi-Fi + INTERNET + VALIDATED) échoue tantôt après 2 s (délai), tantôt en 0,1 s (refus immédiat, cause inconnue). Le Wi-Fi courant est pourtant validé. Contournement 0.4.2 : prendre le réseau déjà validé sans requestNetwork. | Vérifié (journaux) ; cause du refus non identifiée |
| 2026-12-06 | RP Sync (version ≤ 0.3.2, d'après le libellé « Sauvegardées sur kDrive : 94 · en attente : 0 ») : 94 photos envoyées puis vérifiées sur le vrai kDrive ; vignettes réelles affichées. Au même moment, le bandeau indiquait « Connexion à l'appareil photo perdue ». | Vérifié (capture de l'utilisateur) |
| 2026-12-07 | Mac 0.2.0, Feature 5. kDrive réel : 131 fichiers, dont 7 retouches du téléphone (`IMG_4857_auto.jpg`, `IMG_4857_auto_1.jpg`, `IMG_4853_auto.jpg`, `IMG_4848_auto.jpg`, `IMG_4847_auto.jpg`, `IMG_4843_auto.jpg`, `IMG_4842_auto.jpg`, toutes du 2026-12-06). Chacune a son original dans le même dossier jour, donc elles sont rattachées. Le suffixe de collision Android est bien `_auto_1`. Recherche de l'appareil : balayage réel du /24 du Mac (192.168.1.8) en 1,6 s ; appareil éteint, donc rien trouvé. | Vérifié (liste kDrive en cache, test RPSYNC_SCAN) ; boîtier au 192.168.1.10 à vérifier une fois allumé |
