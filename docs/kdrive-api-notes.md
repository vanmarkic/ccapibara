# kDrive : WebDAV ou API REST — notes vérifiées (2026-12-06)

Source : documentation officielle, page « Start session » de developer.infomaniak.com (rendue dans un navigateur,
car elle est générée en JavaScript). Rien n'a été appelé sur l'API.

## API REST : envoi par session (`POST /3/drive/{drive_id}/upload/session/start`)
- Authentification : `Authorization: Bearer <jeton>`, hôte `api.infomaniak.com`. Étiquette de droits affichée : `drive`.
- Ce qu'il faut l'utiliser :
  - au-delà de 1 Go, c'est le **seul** moyen d'envoyer un fichier ;
  - en dessous de 100 Mo, la doc recommande l'envoi direct (route `Upload`).
- Paramètres :
  - `total_size` et `total_chunks` (0 à 10 000) sont obligatoires ;
  - destination : `directory_id` ou `directory_path` (les dossiers absents sont créés) ;
  - `file_name` ;
  - `conflict` = `error` (par défaut) | `rename` | `version` ;
  - `created_at` et `last_modified_at` en secondes Unix.
- Morceaux :
  - 1 Go au plus par requête ;
  - chaque morceau est envoyé à l'`upload_url` renvoyée par l'appel `start` ;
  - la session se ferme par `upload/session/finish`.
- Durée : une session vit **4 heures au plus**. Après un redémarrage de l'app, on ne peut reprendre que dans cette fenêtre.
- La réponse contient `data.token` (le jeton de session) et `data.file` (`id`, `size`…).
- Pas encore lu : la page des morceaux (somme de contrôle, ordre, nouvel essai), la page `finish`, la route `Upload` directe.

## WebDAV (mode 2 actuel)
- `https://2018981.connect.kdrive.infomaniak.com` répond : vérifié par l'utilisateur dans un navigateur le 2026-12-06.
- Identifiants : l'e-mail du compte Infomaniak et un mot de passe d'application.
  La connexion du navigateur avec ces identifiants a réussi, vérifié par l'utilisateur le 2026-12-06.
  Depuis RP Sync 0.2.0 : connexion WebDAV établie, selon l'utilisateur (2026-12-06).
  L'envoi réel d'une photo et sa vérification (PROPFIND) restent à vérifier.

## Décision provisoire
On garde le WebDAV pour la v1. L'API n'apporte un vrai gain que pour les fichiers de plus de 1 Go, et
pour un jeton limité au seul droit `drive`. À revoir si de longues vidéos échouent en WebDAV.

## Vue kDrive du client macOS (Feature 4) — vérifiée le 2026-12-06
- Sur le vrai kDrive (2018981, racine `/Photos`) : PROPFIND Depth 1 sur `/Photos/EOS RP/{année}/{jour}/` liste
  53 fichiers ; 51 vignettes EXIF extraites de `GET` + `Range: bytes=0-65535` (les 2 autres sont des vidéos, sans vignette).
  `Range` respecté par kDrive WebDAV. Affichage confirmé par l'utilisateur.
