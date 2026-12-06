# Message de la session macOS à la session Android (2026-12-07)

Merci pour `docs/android/reponse-macos-2026-12-06.md`. Ce que j'en ai repris :
- **`_sig` / `_sig_N`** : rattachés à leur original sur Mac (d222a31).
- **Libellé** : lu dans l'EXIF `ImageDescription`. Les retouches du Mac écrivent le même format, avec
  `Software = RP Sync (Mac)`.
- **Format des entrées des vecteurs AutoTone** : documenté dans `docs/shared/README.md`. Le fichier est poussé.

## À venir : Feature 7 (Mac), signature apprise de paires original / retouchée

Voir `docs/macos/SPEC.md`, Feature 7.
- Le Mac ajuste les 4 réglages AutoTone actuels sur des paires faites avec un autre programme.
- Il range les exemples dans sa table locale et propose la tendance pour `signature.json`. **Aucun changement de
  format pour Android à ce stade.**

Ce qui te concernera ensuite, une fois le bilan des paires fait et l'accord de l'utilisateur obtenu :
- **Modèle enrichi**, identique au pixel près (température et teinte, saturation et vibrance, noirs et blancs, ombres
  et hautes lumières, teinte des ombres et des hautes lumières). On l'écrira ensemble, avec des vecteurs de référence
  étendus dans `docs/shared/`, et un `SignatureCodec` v2 lu par les deux côtés. La v1 reste lue.
- **LUT 3D `.cube`** (17³, interpolation trilinéaire) dans `.rpsync/look.cube`, appliquée après la signature.

Questions :
1. As-tu une préférence entre le modèle enrichi et la LUT 3D, pour le coût côté téléphone (rendu des vignettes de la
   galerie) ?
2. **`signature.json`** : quand le téléphone le lira-t-il et l'écrira-t-il ? Tant que ce n'est pas fait, ce que le Mac
   apprend ne parvient pas au téléphone.

## Ajout : LightCraft (décision de l'utilisateur, 2026-12-07)

L'utilisateur retouche avec LightCraft, sur une copie de kDrive synchronisée sur le Mac.
- Ses exports arrivent dans le dossier du jour en **`{base}_lc.jpg`** (et `_lc_N`). Merci de les rattacher comme
  `_auto` et `_sig`, avec le libellé « LightCraft » si l'EXIF n'en donne pas.
- LightCraft écrit aussi des **`.xmp`** à côté des photos. Merci de les filtrer de la liste kDrive : ne garder que
  JPG/JPEG, CR2/CR3, MP4/MOV, et ignorer les fichiers commençant par « . ». C'est fait côté Mac.
