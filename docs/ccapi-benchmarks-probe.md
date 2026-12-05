# Benchmarks CCAPI — mesures réelles

- Date : 2026-12-05 22:37 — boîtier : `http://192.168.0.244:8080/`
- Source : app Android de sonde (OkHttp, **keep-alive** : connexions réutilisées).
- Modèle annoncé : Canon EOS RP — firmware : 1.6.0
- Téléphone : Fairphone Fairphone 6, Android 16 (API 36)
- Binding Wi-Fi (socketFactory) : true
- Wi-Fi : iface=wlan0 addr=fe80::4050:67ff:fec1:904/64, 192.168.0.191/24 gw=192.168.0.1 internet=true validated=true

## Endpoints annoncés par GET /ccapi

```
/ccapi/ver100/contents
/ccapi/ver100/deviceinformation
/ccapi/ver100/devicestatus/battery
/ccapi/ver100/devicestatus/lens
/ccapi/ver100/devicestatus/storage
/ccapi/ver100/devicestatus/temperature
/ccapi/ver100/event/monitoring
/ccapi/ver100/event/polling
/ccapi/ver100/functions/autopoweroff
/ccapi/ver100/functions/beep
/ccapi/ver100/functions/cardformat
/ccapi/ver100/functions/datetime
/ccapi/ver100/functions/displayoff
/ccapi/ver100/functions/registeredname/author
/ccapi/ver100/functions/registeredname/copyright
/ccapi/ver100/functions/registeredname/nickname
/ccapi/ver100/functions/registeredname/ownername
/ccapi/ver100/functions/wificonnection
/ccapi/ver100/functions/wifisetting
/ccapi/ver100/functions/wifisetting/set1
/ccapi/ver100/functions/wifisetting/set2
/ccapi/ver100/functions/wifisetting/set3
/ccapi/ver100/shooting/control/af
/ccapi/ver100/shooting/control/drivefocus
/ccapi/ver100/shooting/control/moviemode
/ccapi/ver100/shooting/control/recbutton
/ccapi/ver100/shooting/control/shutterbutton
/ccapi/ver100/shooting/control/shutterbutton/manual
/ccapi/ver100/shooting/information/recordable
/ccapi/ver100/shooting/liveview
/ccapi/ver100/shooting/liveview/afframeposition
/ccapi/ver100/shooting/liveview/angleinformation
/ccapi/ver100/shooting/liveview/flip
/ccapi/ver100/shooting/liveview/flipdetail
/ccapi/ver100/shooting/liveview/rtp
/ccapi/ver100/shooting/liveview/rtpsessiondesc
/ccapi/ver100/shooting/liveview/scroll
/ccapi/ver100/shooting/liveview/scrolldetail
/ccapi/ver100/shooting/settings
/ccapi/ver100/shooting/settings/aeb
/ccapi/ver100/shooting/settings/afmethod
/ccapi/ver100/shooting/settings/afoperation
/ccapi/ver100/shooting/settings/av
/ccapi/ver100/shooting/settings/colorspace
/ccapi/ver100/shooting/settings/colortemperature
/ccapi/ver100/shooting/settings/drive
/ccapi/ver100/shooting/settings/exposure
/ccapi/ver100/shooting/settings/flash
/ccapi/ver100/shooting/settings/iso
/ccapi/ver100/shooting/settings/metering
/ccapi/ver100/shooting/settings/moviequality
/ccapi/ver100/shooting/settings/picturestyle
/ccapi/ver100/shooting/settings/picturestyle/auto
/ccapi/ver100/shooting/settings/picturestyle/faithful
/ccapi/ver100/shooting/settings/picturestyle/finedetail
/ccapi/ver100/shooting/settings/picturestyle/landscape
/ccapi/ver100/shooting/settings/picturestyle/monochrome
/ccapi/ver100/shooting/settings/picturestyle/neutral
/ccapi/ver100/shooting/settings/picturestyle/portrait
/ccapi/ver100/shooting/settings/picturestyle/standard
/ccapi/ver100/shooting/settings/picturestyle/userdef1
/ccapi/ver100/shooting/settings/picturestyle/userdef1/basepicturestyle
/ccapi/ver100/shooting/settings/picturestyle/userdef2
/ccapi/ver100/shooting/settings/picturestyle/userdef2/basepicturestyle
/ccapi/ver100/shooting/settings/picturestyle/userdef3
/ccapi/ver100/shooting/settings/picturestyle/userdef3/basepicturestyle
/ccapi/ver100/shooting/settings/shootingmodedial
/ccapi/ver100/shooting/settings/soundrecording
/ccapi/ver100/shooting/settings/soundrecording/attenuator
/ccapi/ver100/shooting/settings/soundrecording/level
/ccapi/ver100/shooting/settings/soundrecording/windfilter
/ccapi/ver100/shooting/settings/stillimageaspectratio
/ccapi/ver100/shooting/settings/stillimagequality
/ccapi/ver100/shooting/settings/tv
/ccapi/ver100/shooting/settings/wb
/ccapi/ver100/shooting/settings/wbbracket
/ccapi/ver100/shooting/settings/wbshift
```

## GET simples

| HTTP | ms | octets | chemin |
|---|---|---|---|
| 200 | 12 | 188 | /ccapi/ver100/deviceinformation |
| 200 | 10 | 66 | /ccapi/ver100/devicestatus/battery |
| 200 | 12 | 39 | /ccapi/ver100/devicestatus/lens |
| 200 | 9 | 193 | /ccapi/ver100/devicestatus/storage |
| 200 | 8 | 19 | /ccapi/ver100/devicestatus/temperature |
| 200 | 15 | 64 | /ccapi/ver100/functions/autopoweroff |
| 200 | 10 | 65 | /ccapi/ver100/functions/beep |
| 405 | 11 | 0 | /ccapi/ver100/functions/cardformat |
| 0 | 1 | 0 | /ccapi/ver100/functions/datetime |
| 200 | 18 | 66 | /ccapi/ver100/functions/displayoff |
| 200 | 10 | 13 | /ccapi/ver100/functions/registeredname/author |
| 200 | 14 | 16 | /ccapi/ver100/functions/registeredname/copyright |
| 200 | 11 | 20 | /ccapi/ver100/functions/registeredname/nickname |
| 200 | 15 | 16 | /ccapi/ver100/functions/registeredname/ownername |
| 405 | 8 | 0 | /ccapi/ver100/functions/wificonnection |
| 0 | 3 | 0 | /ccapi/ver100/functions/wifisetting |
| 200 | 23 | 217 | /ccapi/ver100/functions/wifisetting/set1 |
| 200 | 12 | 162 | /ccapi/ver100/functions/wifisetting/set2 |
| 200 | 12 | 162 | /ccapi/ver100/functions/wifisetting/set3 |
| 405 | 8 | 0 | /ccapi/ver100/shooting/control/af |
| 0 | 2 | 0 | /ccapi/ver100/shooting/control/drivefocus |
| 200 | 25 | 16 | /ccapi/ver100/shooting/control/moviemode |
| 405 | 10 | 0 | /ccapi/ver100/shooting/control/recbutton |
| 0 | 2 | 0 | /ccapi/ver100/shooting/control/shutterbutton |
| 405 | 20 | 0 | /ccapi/ver100/shooting/control/shutterbutton/manual |
| 0 | 1 | 0 | /ccapi/ver100/shooting/information/recordable |
| 200 | 40 | 7999 | /ccapi/ver100/shooting/settings |
| 200 | 15 | 116 | /ccapi/ver100/shooting/settings/aeb |
| 200 | 10 | 98 | /ccapi/ver100/shooting/settings/afmethod |
| 200 | 8 | 19 | /ccapi/ver100/shooting/settings/afoperation |
| 200 | 13 | 181 | /ccapi/ver100/shooting/settings/av |
| 200 | 10 | 47 | /ccapi/ver100/shooting/settings/colorspace |
| 200 | 10 | 60 | /ccapi/ver100/shooting/settings/colortemperature |
| 200 | 9 | 105 | /ccapi/ver100/shooting/settings/drive |
| 503 | 8 | 32 | /ccapi/ver100/shooting/settings/exposure |
| 200 | 8 | 37 | /ccapi/ver100/shooting/settings/flash |
| 200 | 14 | 205 | /ccapi/ver100/shooting/settings/iso |
| 200 | 10 | 87 | /ccapi/ver100/shooting/settings/metering |
| 503 | 8 | 32 | /ccapi/ver100/shooting/settings/moviequality |
| 200 | 9 | 153 | /ccapi/ver100/shooting/settings/picturestyle |
| 200 | 10 | 400 | /ccapi/ver100/shooting/settings/picturestyle/auto |
| 200 | 9 | 400 | /ccapi/ver100/shooting/settings/picturestyle/faithful |
| 200 | 14 | 400 | /ccapi/ver100/shooting/settings/picturestyle/finedetail |
| 200 | 8 | 400 | /ccapi/ver100/shooting/settings/picturestyle/landscape |
| 200 | 9 | 446 | /ccapi/ver100/shooting/settings/picturestyle/monochrome |
| 200 | 12 | 400 | /ccapi/ver100/shooting/settings/picturestyle/neutral |
| 200 | 10 | 400 | /ccapi/ver100/shooting/settings/picturestyle/portrait |
| 200 | 9 | 400 | /ccapi/ver100/shooting/settings/picturestyle/standard |
| 200 | 9 | 448 | /ccapi/ver100/shooting/settings/picturestyle/userdef1 |
| 200 | 8 | 116 | /ccapi/ver100/shooting/settings/picturestyle/userdef1/basepicturestyle |
| 200 | 11 | 448 | /ccapi/ver100/shooting/settings/picturestyle/userdef2 |
| 200 | 11 | 116 | /ccapi/ver100/shooting/settings/picturestyle/userdef2/basepicturestyle |
| 200 | 9 | 448 | /ccapi/ver100/shooting/settings/picturestyle/userdef3 |
| 200 | 10 | 116 | /ccapi/ver100/shooting/settings/picturestyle/userdef3/basepicturestyle |
| 200 | 11 | 13 | /ccapi/ver100/shooting/settings/shootingmodedial |
| 503 | 9 | 32 | /ccapi/ver100/shooting/settings/soundrecording |
| 503 | 10 | 32 | /ccapi/ver100/shooting/settings/soundrecording/attenuator |
| 503 | 9 | 32 | /ccapi/ver100/shooting/settings/soundrecording/level |
| 503 | 9 | 32 | /ccapi/ver100/shooting/settings/soundrecording/windfilter |
| 200 | 8 | 59 | /ccapi/ver100/shooting/settings/stillimageaspectratio |
| 200 | 9 | 198 | /ccapi/ver100/shooting/settings/stillimagequality |
| 200 | 10 | 438 | /ccapi/ver100/shooting/settings/tv |
| 200 | 9 | 133 | /ccapi/ver100/shooting/settings/wb |
| 200 | 8 | 65 | /ccapi/ver100/shooting/settings/wbbracket |
| 200 | 11 | 103 | /ccapi/ver100/shooting/settings/wbshift |

## Listing des dossiers

| dossier | HTTP | HTTP ?kind=number | pages | fichiers | durée (s) |
|---|---|---|---|---|---|
| /ccapi/ver100/contents | 200 | 200 |  | 0 | 0.020 |
| /ccapi/ver100/contents/sd | 200 | 200 |  | 0 | 0.026 |
| /ccapi/ver100/contents/sd/100CANON | 200 | 200 | 1 | 41 | 0.116 |

## Variantes par fichier

| ext/kind | HTTP | total (ms) | en-têtes (ms) | octets | content-type | erreur |
|---|---|---|---|---|---|---|
| JPG/info | 200 | 21 | 16 | 155 | application/json |  |
| JPG/thumbnail | 200 | 27 | 24 | 14288 | image/jpeg |  |
| JPG/display | 200 | 144 | 96 | 244383 | image/jpeg |  |
| JPG/original | 200 | 866 | 18 | 2793303 | image/jpeg |  |
| MP4/info | 200 | 50 | 47 | 152 | application/json |  |
| MP4/thumbnail | 200 | 48 | 45 | 15825 | image/jpeg |  |
| MP4/display | 400 | 31 | 29 | 37 | application/json |  |
| MP4/original | 200 | 5521 | 29 | 12930776 | video/mp4 |  |

## Latence séquentielle

| kind | n | ok | err | p50 (ms) | p95 (ms) | max (ms) | octets moy. |
|---|---|---|---|---|---|---|---|
| thumbnail | 15 | 15 | 0 | 28 | 44 | 53 | 13390 |
| display | 10 | 10 | 0 | 120 | 137 | 139 | 206155 |
| original | 3 | 3 | 0 | 1026 | 1026 | 1171 | 2616567 |

## Montée en charge

| test | concurrence | durée (s) | n | ok | err | p50 (ms) | p95 (ms) | max (ms) | req/s | MB/s | codes |
|---|---|---|---|---|---|---|---|---|---|---|---|
| thumbnail | 1 | 0.75 | 24 | 24 | 0 | 31 | 34 | 37 | 31.9 | 0.32 | 200×24 |
| thumbnail | 2 | 0.35 | 24 | 24 | 0 | 24 | 29 | 76 | 68.3 | 0.69 | 200×24 |
| thumbnail | 3 | 0.39 | 24 | 24 | 0 | 40 | 65 | 76 | 61.8 | 0.63 | 200×24 |
| thumbnail | 4 | 0.41 | 24 | 24 | 0 | 38 | 188 | 232 | 59.2 | 0.60 | 200×24 |
| thumbnail | 5 | 0.25 | 24 | 24 | 0 | 38 | 97 | 109 | 96.5 | 0.98 | 200×24 |
| thumbnail | 6 | 0.41 | 24 | 24 | 0 | 50 | 239 | 299 | 59.3 | 0.60 | 200×24 |
| thumbnail | 7 | 0.35 | 24 | 24 | 0 | 59 | 188 | 252 | 69.0 | 0.70 | 200×24 |
| thumbnail | 8 | 1.79 | 24 | 24 | 0 | 56 | 79 | 1705 | 13.4 | 0.14 | 200×24 |
| display | 1 | 3.00 | 24 | 24 | 0 | 119 | 172 | 222 | 8.0 | 1.47 | 200×24 |
| display | 2 | 1.98 | 24 | 24 | 0 | 144 | 264 | 303 | 12.1 | 2.22 | 200×24 |
| display | 3 | 3.60 | 24 | 24 | 0 | 228 | 480 | 2102 | 6.7 | 1.22 | 200×24 |
| display | 4 | 2.15 | 24 | 24 | 0 | 332 | 511 | 603 | 11.2 | 2.05 | 200×24 |
| display | 5 | 3.16 | 24 | 24 | 0 | 296 | 622 | 2116 | 7.6 | 1.39 | 200×24 |
| display | 6 | 4.06 | 24 | 24 | 0 | 706 | 1661 | 1709 | 5.9 | 1.09 | 200×24 |
| display | 7 | 3.09 | 24 | 24 | 0 | 419 | 730 | 2029 | 7.8 | 1.43 | 200×24 |
| display | 8 | 1.68 | 24 | 24 | 0 | 515 | 706 | 860 | 14.2 | 2.62 | 200×24 |
| thumbnail+bg-original | 1 | 1.77 | 24 | 24 | 0 | 68 | 82 | 130 | 13.5 | 0.14 | 200×24 |
| thumbnail+bg-original | 2 | 1.17 | 24 | 24 | 0 | 85 | 134 | 141 | 20.5 | 0.21 | 200×24 |
| thumbnail+bg-original | 3 | 0.74 | 24 | 24 | 0 | 87 | 93 | 119 | 32.6 | 0.33 | 200×24 |
| thumbnail+bg-original | 4 | 0.65 | 24 | 24 | 0 | 98 | 139 | 161 | 37.0 | 0.38 | 200×24 |
| thumbnail+bg-original | 5 | 0.57 | 24 | 24 | 0 | 106 | 138 | 148 | 42.1 | 0.43 | 200×24 |
| thumbnail+bg-original | 6 | 0.57 | 24 | 24 | 0 | 116 | 195 | 329 | 42.3 | 0.43 | 200×24 |
| thumbnail+bg-original | 7 | 0.36 | 24 | 24 | 0 | 90 | 131 | 140 | 67.3 | 0.68 | 200×24 |
| thumbnail+bg-original | 8 | 1.82 | 24 | 24 | 0 | 93 | 155 | 1654 | 13.2 | 0.13 | 200×24 |
| original | 1 | 1.99 | 1 | 1 | 0 | 1986 | 1986 | 1986 | 0.5 | 1.62 | 200×1 |
| original | 2 | 0.78 | 2 | 1 | 1 | 779 | 779 | 779 | 1.3 | 2.01 | 503×1 200×1 |

## Récupération après erreur

| test | concurrence en erreur | retour à 200 sur /ccapi (s) |
|---|---|---|
| original | 2 | 0.0 |

Boîtier joignable après la charge : true

## Event polling

| requête | HTTP | total (ms) | octets |
|---|---|---|---|
| /ccapi/ver100/event/polling | 200 | 14 | 382 |
| /ccapi/ver100/event/polling?timeout=immediately | 400 | 9 | 37 |

## Journal brut

`ccapi-samples/probe-log.tsv`, en-têtes dans `ccapi-samples/headers/`.
