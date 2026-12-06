# Visages : LiteRT plutôt que MediaPipe Tasks (inspection du 2026-12-06)

Contexte : l'utilisateur est sur Murena /e/OS, sans services Google, et veut une détection de visages sur
l'appareil pour exposer correctement les visages (baguette). La reconnaissance de personnes viendra ensuite.

## Inspection des paquets (Maven Google, sans rien exécuter)

| Paquet | Constat | Verdict |
|---|---|---|
| `com.google.mediapipe:tasks-vision` 1.3.0 → `tasks-core` 1.3.0 | dépend de `com.google.android.datatransport:transport-runtime` et `transport-backend-cct` (Clearcut/Firelog) ; `TasksStatsLoggerFactory.create` renvoie **toujours** `TasksStatsProtoLogger`, et `RemoteLoggingClient` envoie par `CCTDestination` (source `COREML_ON_DEVICE_SOLUTIONS`). Données : nom du paquet de l'app, sa version, nom de la tâche, nombre d'appels, erreurs, infos système (structures `MediaPipeLoggingProto`). Aucune option pour désactiver. JNI arm64 : 16,6 Mo. | **Écarté** : télémétrie vers Google, non désactivable |
| `com.google.ai.edge.litert:litert` 2.4.1 (+ `litert-api`) | aucune dépendance de transport ; aucune référence à `datatransport`, `clearcut`, `HttpURLConnection` ni `java.net.URL` dans les classes ; chaînes natives : seulement des URL de documentation. JNI arm64 : 5,7 Mo. | **Retenu** : moteur seul, sans réseau |
| `android.media.FaceDetector` (AOSP) | intégré au système, aucune dépendance, aucun réseau ; ancien, ne détecte bien que les visages de face et bien éclairés | repli possible |

Limite : c'est une inspection statique (dépendances, classes, chaînes). Le trafic réel n'a pas été observé
sur /e/OS.

## Conséquence

Détection : modèle BlazeFace (`.tflite`, Apache 2.0) exécuté par LiteRT. Décodage des ancres et
suppression des recouvrements (NMS) écrits dans l'app (environ 150 lignes, testables).
Reconnaissance de personnes (plus tard) : même moteur, avec un modèle d'empreinte de visage. Sa licence
est à vérifier modèle par modèle.
