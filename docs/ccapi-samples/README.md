# Échantillons CCAPI (phase 0)

Rempli par `tools/ccapi-probe.sh` sur le boîtier réel. **Rien ici ne doit être écrit à la main** :
les modèles de données et les mocks de test sont dérivés de ces fichiers.

- `json/` : réponses JSON (n° de série, MAC, propriétaire masqués par défaut ; `-R` pour désactiver).
- `headers/` : en-têtes HTTP de chaque réponse (Content-Length, keep-alive, Content-Type).
- `probe-log.tsv` : toutes les requêtes (statut, latences, octets).
- `file-index.txt` : chemins des fichiers média trouvés.
- `binary/`, `raw/` : vignettes / aperçus / corps non-JSON — **ignorés par git** (photos personnelles).

## Lancer

Sur un ordinateur (ou Termux) connecté au Wi-Fi du boîtier, CCAPI active, carte avec ≥ 500 photos de préférence
(RAW+JPEG, et une vidéo si possible), batterie chargée, mise en veille auto désactivée :

```sh
tools/ccapi-probe.sh -H <ip-du-boîtier>          # tout (~2-5 min)
tools/ccapi-probe.sh -H <ip> -L                   # découverte seule, sans charge
tools/ccapi-probe.sh -H <ip> -E                   # + test event polling (déclencher pendant 30 s)
```

Puis committer `docs/ccapi-samples/` et `docs/ccapi-benchmarks.md`.
