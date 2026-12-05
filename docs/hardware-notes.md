# Constats sur le matériel réel

Chaque ligne indique sa source. « Vérifié » = observé sur le boîtier / téléphone de l'utilisateur.

| Date | Constat | Source |
|---|---|---|
| 2026-12-05 | Mode Wi-Fi « connexion smartphone » (point d'accès du boîtier) : le boîtier est en `192.168.1.2`, le téléphone reçoit `192.168.1.10/24`, passerelle par défaut = `192.168.1.2` (= boîtier). | Vérifié (écran du boîtier + sonde 0.1.0) |
| 2026-12-05 | Sur ce Wi-Fi, Android annonce `NET_CAPABILITY_INTERNET=true` mais `VALIDATED=false`. Le réseau Internet doit donc être choisi sur `VALIDATED`, pas sur `INTERNET`. | Vérifié (sonde 0.1.0, Fairphone 6) |
| 2026-12-05 | Le menu des fonctions Wi-Fi du RP montre 4 entrées (smartphone, ordinateur/EOS Utility, imprimante, Web service) et aucune entrée CCAPI visible. | Vérifié (photo). Interprétation (activation CCAPI absente ?) NON vérifiée. |
| 2026-12-05 | `GET /ccapi` sur le port 8080 : non testé à la bonne IP (la sonde visait 192.168.0.1 par erreur). | — |
