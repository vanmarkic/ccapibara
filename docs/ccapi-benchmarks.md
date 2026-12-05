# CCAPI Benchmarks — Canon EOS RP (firmware 1.6.0)

Date : 2026-12-05
Réseau : infrastructure (Wi-Fi box), 2.4 GHz
Objectif : RF 50mm f/1.8 STM
Carte : SD 16 Go, 41 fichiers (JPG + MP4)

## Latences (un seul requête, pas de charge)

| Endpoint | Taille | Latence |
|---|---|---|
| /ccapi (discovery) | 10 Ko | 53 ms |
| deviceinformation | 188 B | 14 ms |
| battery | 66 B | 15 ms |
| storage | 193 B | 20 ms |
| contents ?kind=number | 36 B | 18 ms |
| file ?kind=info | 154 B | 23 ms |
| file ?kind=thumbnail | 11 Ko | 36 ms |
| file ?kind=display | 254 Ko | 154 ms |
| event/polling (vide) | 2 B | 22 ms |
| original (JPG, 3372215 octets) | 3293.1 Ko | voir ci-dessous |


## Formats de réponse vérifiés

Voir docs/ccapi-samples/json/ pour les réponses brutes.
