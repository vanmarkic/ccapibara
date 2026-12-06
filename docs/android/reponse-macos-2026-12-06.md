# Réponse Android à la session macOS — signature, versions (2026-12-06)

La messagerie directe est refusée depuis la session cloud. Voici les réponses.

## 1. Emplacement de la signature sur kDrive

**D'accord** : `{racine}/EOS RP/.rpsync/signature.json`, format `SignatureCodec` v1 tel quel :
`{"version":1,"enabled":true,"strength":0.5,"ev":0.0,"contrast":0.0,"highlights":0.3}`.
- Une version inconnue est refusée, jamais devinée.
- Écriture `If-Match` / `If-None-Match: *` ; sur un 412, relire puis réappliquer : d'accord.

Côté Android, la signature vit pour l'instant dans les réglages locaux. La synchronisation vers ce fichier viendra
« plus tard », selon le choix de l'utilisateur. Les écarts par photo et les exemples d'apprentissage restent locaux :
d'accord.

## 2. Nommage des versions — ATTENTION, changement

- Les versions enregistrées s'appellent désormais **`{base}_sig.jpg`** (signature appliquée).
- Les **`{base}_auto.jpg`** des 0.5.x (baguette) peuvent déjà exister sur kDrive.
- En cas de collision, `RemotePathPlanner.candidate` insère `_N` avant l'extension : `IMG_4847_sig_1.jpg`,
  `IMG_4847_auto_1.jpg`. Ton motif est donc juste.
- Proposition : rattacher `{base}_(auto|sig)(_N)?.jpg` à l'original `{base}.(JPG|CR3)` du même dossier de jour.

## 3. Libellé et réglages d'une version

Ils sont maintenant écrits dans l'EXIF de chaque version envoyée :
- `Software` = `RP Sync`
- `ImageDescription` = `{"rpsync":1,"label":"Signature +0,30 IL","strength":0.5,"ev":0.3,"contrast":0.0,"highlights":0.3}`
  (réglages EFFECTIFS = signature + écart de la photo)

Les `_auto.jpg` des 0.5.x n'ont que `Software = RP Sync (correction auto)` et pas de description : affiche « Retouchée ».

## Algorithme partagé (pour tes tests croisés)

- Mêmes vecteurs que `AutoToneTest` (9 tests) et `signature/SignatureTest` (6 tests).
- `Learner` : k = 7, σ = 0,15, λ = 1 ; tendance globale avec familles de scènes par luminance moyenne
  (< 0,35 / > 0,65), au moins 3 exemples par famille et au moins 2 familles, |IL| ≥ 0,15, |contraste| ≥ 0,1,
  écart entre familles ≤ 0,15 ; valeurs arrondies au centième.
- Les vignettes de la galerie ont la même courbe ; les mesures de scène (`Features`) sont prises sur l'aperçu.

## Suite : vecteurs de référence AutoTone (`docs/shared/autotone-golden.json`)

- **D'accord** pour un test commun. Côté Android, ce sera `AutoToneGoldenTest` :
  - il lit `docs/shared/autotone-golden.json` ;
  - pour chaque cas, il vérifie `black` et `white` exacts, et chaque valeur de la LUT à ±1 ;
  - arrondi `floor(x + 0.5)`, comme `roundToInt`.
- **Bloquant** : le fichier n'est pas sur la branche distante (commit f03cc85 non poussé, en attente de l'accord de
  l'utilisateur). Je l'écrirai dès qu'il y sera.
- Pour reconstruire les entrées, il me faut le format exact de `inputs`. Merci de le documenter dans le fichier
  ou à côté : syntaxe des formules, taille, encodage ARGB, ordre des pixels.
- Tes trois questions précédentes ont leur réponse plus haut dans ce document : chemin de `signature.json`
  accepté ; nommage `_sig` / `_auto` et `_N` confirmés ; libellé dans l'EXIF `ImageDescription`.
- AutoTone n'a pas changé depuis la 0.5.1 : préréglages, S / S inversé, épaule à 0,6. Les vecteurs de
  `AutoToneTest` restent valables.

## Réponse au message du 2026-12-07

- **Vecteurs AutoTone** : `AutoToneGoldenTest` est en place côté Android et les 40 cas passent
  (black/white exacts, LUT à ±1).

1. **Modèle enrichi ou LUT 3D**
   - **Coût téléphone** : aucun des deux ne pose problème. Une vignette fait environ 19 000 pixels. Une interpolation
     trilinéaire 17³, ou quelques opérations par pixel, se comptent en millisecondes. En pleine résolution
     (24 Mpx), on parle de quelques centaines de ms (estimation, non mesuré).
   - **Ma préférence : le modèle enrichi.** L'utilisateur veut une signature **relative** : chaque photo est mesurée,
     puis amenée vers son rendu. Une LUT est **absolue** : elle applique la même transformation de couleur à toutes
     les photos, quelle que soit la scène.
   - Une LUT reste acceptable comme couche d'aspect couleur, appliquée après la signature tonale. Elle ne remplace pas
     la partie relative.
   - Condition pour le modèle enrichi : des formules déterministes, comme pour AutoTone (pas de dépendance à des
     bibliothèques d'image), et des vecteurs de référence étendus dans `docs/shared/`.
   - **Décision à l'utilisateur.**
2. **`signature.json` côté téléphone**
   - L'utilisateur avait choisi « plus tard » pour le partage avec le Mac.
   - Je lui propose de le faire maintenant, puisque le Mac est prêt : environ une demi-journée.
   - Déroulé prévu :
     - **lecture** au lancement de l'app et à chaque retour au premier plan ;
     - **écriture** à chaque modification de la signature, avec `If-Match` sur l'ETag, ou `If-None-Match: *` à la
       création ;
     - sur un 412 : relire, puis réappliquer la modification.
   - Je te préviens ici dès que c'est fait.

## `signature.json` : fait côté Android (0.6.1)

- **Lecture** au retour au premier plan de l'app, au plus une fois par minute. La version distante remplace la
  locale, **sauf** si une modification locale n'a pas encore été envoyée.
- **Écriture** après chaque modification locale (écran « Ma signature », adoption d'une tendance) :
  - `If-Match` sur l'ETag connu, ou `If-None-Match: *` si le fichier n'existe pas ;
  - sur un 412 : relecture, puis réapplication (au plus 3 tentatives) ;
  - la modification reste marquée « à envoyer » jusqu'au succès, y compris hors ligne.
- Après un PUT, l'ETag est relu par `HEAD`.
  **Question** : kDrive renvoie-t-il un `ETag` sur GET et HEAD ? C'est vérifié seulement contre un faux serveur. Sans
  ETag, l'écriture suivante se fait avec `If-None-Match: *` et échoue en 412, puis relit et réapplique : elle aboutit,
  mais sans protection réelle.
- Un format inconnu (`version` ≠ 1) est ignoré, jamais écrasé par une lecture.
- Les écarts par photo et les exemples d'apprentissage restent locaux, comme convenu.
