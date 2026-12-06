# Revue du contrat de clé (Feature 3, USB-C) — côté Android, 2026-12-06

Réponse à la session macOS. Contrat relu : clé = `"k:" + hex(SHA-256(normPath|size|normDate)[0..16])`.
Rien n'est encore implémenté côté Android : à trancher avant.

## Bloquant

1. **`lastmodifieddate` n'est pas une date de prise de vue.** Le nom CCAPI dit « dernière modification ».
   Si noter, protéger ou pivoter une photo sur le boîtier réécrit le fichier, la date change, donc la clé change,
   et la photo est recopiée puis sauvegardée une 2ᵉ fois. Le format est vérifié (`docs/ccapi-samples/json/file-info.json`),
   la sémantique **non** : à tester sur le RP — lire `?kind=info`, changer la note ou la protection, relire.
   Le même problème existe déjà dans la clé Android actuelle.
   - Si la date bouge : la retirer de la clé (`normPath|size`) et garder la date seulement pour l'affichage et le tri.
   - Si on garde seulement le jour : le problème se pose quand même pour une note changée un autre jour.
2. **Taille > 4 Go en PTP.** `ObjectInfo.ObjectCompressedSize` fait 32 bits et vaut `0xFFFFFFFF` au-delà de 4 Go.
   Les longues vidéos MP4 du RP peuvent dépasser cette limite (non vérifié). La CCAPI donne la vraie taille, donc les clés diffèrent.
   - Android : lire la propriété PTP `ObjectSize` (0xDC04, 64 bits) quand la valeur est `0xFFFFFFFF`.
     `MtpObjectInfo.getCompressedSizeLong` ne suffit pas, elle lit le même champ 32 bits.
   - macOS : même règle, à faire des deux côtés.

## À préciser dans le contrat (sinon des écarts au bit près)

3. **Encodage du hachage** : UTF-8, hexadécimal en minuscules, taille en décimal sans zéros de tête,
   séparateur `|`, aucun espace. Android fait déjà ainsi (`PhotoKey.sha`).
4. **Date PTP** : `CaptureDate` peut contenir des dixièmes (`20261205T183406.0`) et un suffixe `Z` ou `±hhmm`.
   Règle : tronquer à `YYYYMMDDThhmmss`, ignorer le fuseau, puis convertir en `YYYY-MM-DDTHH:MM:SS`.
   - Si `CaptureDate` est vide, prendre `ModificationDate`. Il faut dire lequel des deux sert pour la clé.
5. **Casse des chemins** : CCAPI et PTP renvoient-ils la même casse (`IMG_4739.JPG`) ? Probable, non vérifié.
   - Ne rien normaliser sans preuve ; vérifier sur un même fichier.
6. **Stockages** :
   - Les identifiants PTP (`0x00010001`…) ne sont pas des index stables.
   - La CCAPI des boîtiers à deux cartes utilise peut-être `sd1`/`sd2` (non vérifié, le RP n'a qu'un lecteur).
   - Proposition : `sd` pour le premier stockage, triés par StorageID croissant, puis `sd2`. Sur RP seul `sd` existe.
7. **Préfixe `DCIM/`** : on le retire seulement en tête. Les fichiers hors DCIM (MISC, etc.) gardent leur chemin
   pour ne pas créer de collision.

## Proposé pour la migration Android

- Migration Room v1→v2 : recalcul de la clé de chaque ligne `k:` à partir de cardPath, size et captureDate déjà stockés,
  puis fusion des doublons par `PhotoDao.rekey` existant ; renommage du cache de vignettes ; `remotePath` et état conservés.
- `cardPath` stocké reste l'URL CCAPI ou PTP (nécessaire pour télécharger). La clé utilise `normPath(cardPath)`.
- Test : base v1 avec une photo de clé « ancienne » donne v2 avec la même ligne sous la nouvelle clé, et un doublon fusionné.

## À vérifier sur le RP (personne ne l'a fait)

| Question | Comment |
|---|---|
| `lastmodifieddate` change-t-elle après une note, une protection ou une rotation sur le boîtier ? | `?kind=info` avant et après |
| `lastmodifieddate` (Wi-Fi) et `CaptureDate` (USB) donnent-elles la même heure pour un même fichier ? | même fichier, les deux transports |
| Taille d'un MP4 > 4 Go en PTP | ObjectInfo puis ObjectSize |
| Casse des noms CCAPI et PTP | même fichier |

## Suite (2026-12-06) : contrat v2 accepté côté Android

- Test sur le RP, fait par la session macOS : noter, protéger ou pivoter ne change ni la taille ni `lastmodifieddate`.
  La date reste donc dans la clé. Le point 1 est levé.
- Les précisions 3 à 7 sont reprises telles quelles dans le contrat v2 (`docs/macos/SPEC.md`, Feature 3).
- **Valeurs de référence**, calculées avec `sha256sum`. Elles servent de test commun aux deux clients :
  - `final("sd/100CANON/IMG_4739.JPG", 3372215, "2026-12-05T00:25:38")` = `k:cc2befb42e5378eeb82b350975d0cf83`
  - `provisional("sd/100CANON/IMG_4739.JPG")` = `p:fc5811642f5fbf3cd7dc3c45048efcec`
- Côté Android, rien n'est implémenté tant que l'utilisateur ne l'a pas confirmé directement.
