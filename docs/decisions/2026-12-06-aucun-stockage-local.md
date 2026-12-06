# Décision : aucun stockage de photos sur le téléphone ni sur l'ordinateur (2026-12-06)

**Décision de l'utilisateur**, en ses mots : « on veut rien stocker sur le téléphone », « ni même sur l'ordi ».
Elle s'applique aux **deux clients** : Android et macOS.

## Règle

- Les originaux vont **directement de l'appareil photo à kDrive, en flux**. Ils ne sont jamais écrits dans le
  stockage du téléphone ou de l'ordinateur. La lecture sur l'appareil et le PUT WebDAV se font en même temps,
  à travers un tampon en mémoire borné (1 Mio sur Android).
- **Exceptions validées par l'utilisateur** (Android) :
  - un cache **privé de vignettes** (≈ 15 Ko par photo), pour afficher la galerie sans l'appareil ;
  - un **fichier temporaire** pour partager une photo ou lire une vidéo, effacé après 1 h et au lancement suivant.
- Les **aperçus plein écran** restent en mémoire et ne sont jamais écrits.
- Le mode « Avec l'app kDrive » est **retiré** : il exigeait un dossier local que l'app kDrive envoyait.
  Il reste deux modes : **Manuel**, et **Directement vers kDrive**.

## Conséquences communes

- kDrive est consulté **avant** de lire l'appareil. Une photo déjà présente au chemin prévu, avec la même taille,
  est adoptée sans transfert (règle commune, cf. le message de la session macOS sur `uploadNoOverwrite`).
- WebDAV exige un Content-Length exact. On le connaît avant l'envoi : c'est la taille donnée par l'appareil
  (CCAPI `filesize`, PTP ObjectSize). Un envoi coupé repart de l'appareil, il n'y a pas de reprise partielle
  du PUT en WebDAV.
- Sans connexion Internet au moment où l'appareil est joignable, rien ne part. Sur le Wi-Fi de l'appareil,
  Internet passe par le réseau cellulaire, s'il est autorisé dans les réglages. En USB-C, le Wi-Fi du téléphone sert.
- Les copies faites par les versions d'avant (Android : `Pictures/EOS RP/`) ne sont **pas effacées
  automatiquement**. C'est à l'utilisateur de décider.

## État Android (0.4.0)

Implémenté et testé avec de faux serveurs et de faux appareils (`CameraStreamTest`, `FakeWebDavTest`). Pas encore
testé avec le vrai RP et le vrai kDrive.
