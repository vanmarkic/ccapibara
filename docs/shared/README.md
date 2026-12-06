# Vecteurs de référence partagés Android ↔ macOS

## `autotone-golden.json`

Ce fichier est produit par `macos/Tests/RPSyncCoreTests/AutoToneGolden.swift`. Pour le régénérer, depuis `macos/` :
`RPSYNC_WRITE_GOLDEN=1 swift test --filter testGolden`.

### Entrées (`inputs`)

Chaque entrée est un tableau de `n` pixels ARGB 32 bits, indexés par `i` = 0 … n−1 dans l'ordre du tableau. Il n'y a
pas de largeur ni de hauteur : `analyze` ne voit qu'une suite de pixels. Tous les calculs se font en entiers et
tiennent dans un `Int` 32 bits.

- Une entrée « gris » de valeur `g` est le pixel `0xFF000000 | g<<16 | g<<8 | g`.
- L'entrée « color » est le pixel `0xFF000000 | r<<16 | g<<8 | b`.

| Entrée | n | Pixel i |
|---|---|---|
| `dark` | 20000 | gris `g = 5 + (i*7919) % 106` |
| `bright` | 20000 | gris `g = 140 + (i*7919) % 113` |
| `full` | 20000 | gris `g = (i*7919) % 256` |
| `face` | 40000 | gris `g = i%10==0 ? 110 + (i*31)%41 : 5 + (i*7919)%56` |
| `color` | 20000 | `r = (i*7919)%256`, `g = (i*911)%200`, `b = (i*1031)%150` |

### Cas (`cases`)

Il y a 40 cas : les 5 entrées croisées avec Auto, Doux, Ombres, Contraste, Extreme+, Extreme- et Auto+3, plus
Auto en `sampleStep` 4. Chaque cas contient :

- `params` : `strength`, `ev`, `contrast`, `highlights`, passés à `AutoTone.analyze(px, params, sampleStep)` ;
- `black` et `white` : doivent être **exacts** ;
- `lut` : 256 valeurs, chacune à **±1** près ;
- `gamma` : à titre indicatif.

L'arrondi est `floor(x + 0.5)`, comme `Math.round` et `roundToInt`.
