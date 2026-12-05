# RP Sync — backup Canon EOS RP → kDrive

État : **phase 0** (sonde CCAPI). L'app RP Sync n'existe pas encore.

## Sonde CCAPI (phase 0)

Deux outils équivalents, en lecture seule (GET uniquement), qui produisent
`docs/ccapi-samples/` et `docs/ccapi-benchmarks.md` :

- `tools/ccapi-probe.sh` : depuis un ordinateur sur le Wi-Fi du boîtier (curl, jq, awk, perl).
- module `:probe` : APK Android « Sonde CCAPI », lancé depuis le téléphone. Il teste en plus
  le routage double réseau (Wi-Fi du boîtier via `socketFactory` + cellulaire).

### APK de sonde

1. Installer l'APK (autoriser les sources inconnues). Package distinct de la future app.
2. Activer la CCAPI sur le boîtier, connecter le téléphone à son Wi-Fi.
   Si Android propose « ce réseau n'a pas accès à Internet, rester connecté ? » → **Oui**.
3. « Détecter » : obtient le réseau Wi-Fi et propose la passerelle comme IP du boîtier (hypothèse).
4. « Lancer la sonde » (≈ 2-5 min, écran allumé), puis « Événements 30 s » en déclenchant,
   puis « Double réseau » (données mobiles activées).
5. « Partager (zip) » → s'envoyer le zip, puis le décompresser dans `docs/` et committer.

### Build

```sh
export RPSYNC_KEYSTORE=/chemin/cle.jks RPSYNC_KEYSTORE_PASSWORD=… RPSYNC_KEY_ALIAS=… RPSYNC_KEY_PASSWORD=…
./gradlew :probe:assembleRelease      # sans RPSYNC_KEYSTORE : APK release non signé
./gradlew :probe:testDebugUnitTest
```
