#!/usr/bin/env bash
# ccapi-probe.sh — Phase 0 : sonde CCAPI en lecture seule + benchmarks de charge.
#
# Principe : AUCUN endpoint n'est codé en dur hormis le point d'entrée `GET /ccapi`.
# Tous les autres chemins sont découverts dans les réponses du boîtier.
# Les seuls paramètres de requête essayés (?kind=..., ?page=...) sont des HYPOTHÈSES :
# le script enregistre le code HTTP obtenu pour chacun, succès ou échec.
#
# Sécurité : uniquement des requêtes GET. Aucun POST/PUT/DELETE, aucune
# action sur le boîtier ni sur la carte.
#
# Prérequis : bash >= 3.2, curl, jq, awk, perl (pour l'horloge en ms sur macOS).
# Machine : un ordinateur (ou Termux) connecté au Wi-Fi du boîtier, ou au même réseau.
#
# Usage :
#   tools/ccapi-probe.sh -H 192.168.1.2 [-P 8080] [options]
#
# Options :
#   -H host        IP du boîtier (obligatoire)
#   -P port        port (défaut 8080 — hypothèse, à confirmer)
#   -o dir         dossier de sortie des échantillons (défaut docs/ccapi-samples)
#   -b file        rapport de benchmark (défaut docs/ccapi-benchmarks.md)
#   -u user:pass   authentification digest, si le boîtier en exige une
#   -m max         concurrence max de la montée en charge (défaut 8)
#   -n reqs        requêtes par palier de concurrence (défaut 24)
#   -E             test d'event polling interactif (vous déclenchez pendant 30 s)
#   -L             sauter les benchmarks de charge (découverte seule)
#   -R             NE PAS masquer n° de série / MAC dans les JSON enregistrés
#   -h             aide

set -uo pipefail

HOST=""; PORT=8080; OUT="docs/ccapi-samples"; REPORT="docs/ccapi-benchmarks.md"
AUTH=""; MAXC=8; REQS=24; EVENT_TEST=0; SKIP_LOAD=0; REDACT=1
MAX_DIRS=300; REQ_TIMEOUT=20

usage() { sed -n '2,30p' "$0" | sed 's/^# \{0,1\}//'; exit "${1:-0}"; }

while getopts "H:P:o:b:u:m:n:ELRh" opt; do
  case "$opt" in
    H) HOST="$OPTARG" ;; P) PORT="$OPTARG" ;; o) OUT="$OPTARG" ;; b) REPORT="$OPTARG" ;;
    u) AUTH="$OPTARG" ;; m) MAXC="$OPTARG" ;; n) REQS="$OPTARG" ;;
    E) EVENT_TEST=1 ;; L) SKIP_LOAD=1 ;; R) REDACT=0 ;; h) usage 0 ;; *) usage 1 ;;
  esac
done
[ -n "$HOST" ] || { echo "erreur : -H host obligatoire" >&2; usage 1; }
for b in curl jq awk perl; do command -v "$b" >/dev/null || { echo "manque : $b" >&2; exit 1; }; done

BASE="http://${HOST}:${PORT}"
mkdir -p "$OUT/json" "$OUT/headers" "$OUT/binary" "$OUT/raw"
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
LOG="$OUT/probe-log.tsv"
printf 'ts\tmethod\tstatus\ttime_total\ttime_connect\tttfb\tbytes\tcontent_type\turl\n' > "$LOG"

now() { perl -MTime::HiRes=time -e 'printf "%.3f\n", time'; }
log() { printf '[%s] %s\n' "$(date +%H:%M:%S)" "$*" >&2; }

CURL_COMMON=(-s -g --max-time "$REQ_TIMEOUT" --connect-timeout 5)
[ -n "$AUTH" ] && CURL_COMMON+=(--digest -u "$AUTH")
export CURL_AUTH="$AUTH" REQ_TIMEOUT

# Nom de fichier sûr à partir d'un chemin + query
slug() { printf '%s' "$1" | sed -e 's#^/##' -e 's#[/?&=]#_#g' -e 's#[^A-Za-z0-9._-]#-#g' | cut -c1-180; }

# Masque les champs identifiants (n° de série, MAC, GUID…) avant enregistrement
redact() {
  if [ "$REDACT" = 1 ]; then
    jq 'walk(if type=="object" then with_entries(
          if (.key|test("serial|mac|guid|uuid|owner|copyright|author";"i")) and (.value|type)=="string"
          then .value="<redacted>" else . end) else . end)' 2>/dev/null || cat
  else cat; fi
}

# GET : enregistre en-têtes + corps, journalise la mesure.
#   get <path> [save_mode]   save_mode = json (défaut) | binary | discard
# Retourne : écrit le statut HTTP dans $TMP/last_status, le corps dans $TMP/last_body
get() {
  local path="$1" mode="${2:-json}" s url hdr body w
  url="${BASE}${path}"; s="$(slug "$path")"
  hdr="$OUT/headers/$s.txt"; body="$TMP/last_body"
  [ "$mode" = discard ] && body=/dev/null
  w=$(curl "${CURL_COMMON[@]}" -D "$hdr" -o "$body" \
        -w '%{http_code}\t%{time_total}\t%{time_connect}\t%{time_starttransfer}\t%{size_download}\t%{content_type}' "$url")
  [ -n "$w" ] || w=$'000\t0\t0\t0\t0\t'
  printf '%s\tGET\t%s\t%s\n' "$(now)" "$w" "$path" >> "$LOG"
  printf '%s' "${w%%$'\t'*}" > "$TMP/last_status"
  case "$mode" in
    json)
      if jq -e . "$body" >/dev/null 2>&1; then redact < "$body" > "$OUT/json/$s.json"
      elif [ -s "$body" ]; then cp "$body" "$OUT/raw/$s.bin"; fi ;;
    binary) [ -s "$body" ] && cp "$body" "$OUT/binary/$s" ;;
  esac
  printf '%s' "$w"
}
status() { cat "$TMP/last_status"; }

# Extrait de la dernière réponse tous les chemins /ccapi/... (relatifs ou absolus)
extract_paths() {
  jq -r '.. | strings' "$TMP/last_body" 2>/dev/null \
    | sed -n -e "s#^https\{0,1\}://[^/]*\(/ccapi/.*\)#\1#p" -e 's#^\(/ccapi/.*\)#\1#p' | sort -u
}
is_media() { printf '%s' "$1" | grep -Eiq '\.(jpe?g|cr3|cr2|mp4|mov|hif|heic|wav)$'; }

alive() { local c; c=$(curl "${CURL_COMMON[@]}" --max-time 3 -o /dev/null -w '%{http_code}' "$BASE/ccapi"); [ "$c" = 200 ]; }

wait_recovery() { # mesure le temps jusqu'à ce que GET /ccapi réponde 200 (max 90 s)
  local t0 t; t0=$(now)
  for _ in $(seq 1 90); do alive && { t=$(now); awk -v a="$t0" -v b="$t" 'BEGIN{printf "%.1f", b-a}'; return 0; }; sleep 1; done
  echo "NO_RECOVERY_90s"; return 1
}

########################################################################
# 1. Découverte
########################################################################
log "1/7 Découverte : GET $BASE/ccapi"
get /ccapi json >/dev/null
[ "$(status)" = 200 ] || { log "ÉCHEC : GET /ccapi → HTTP $(status). Boîtier injoignable ou port faux."; exit 2; }
cp "$TMP/last_body" "$TMP/ccapi_root.json"
extract_paths > "$TMP/all_paths.txt"
log "  $(wc -l < "$TMP/all_paths.txt" | tr -d ' ') chemins annoncés"

# GET sur chaque endpoint annoncé, sauf ceux qui peuvent bloquer ou streamer.
# (GET est censé être sans effet de bord ; liste d'exclusion par prudence.)
DENY='liveview|polling|monitoring|scroll|stream|contents'
grep -Eiv "$DENY" "$TMP/all_paths.txt" > "$TMP/simple_paths.txt" || true
log "2/7 GET sur $(wc -l < "$TMP/simple_paths.txt" | tr -d ' ') endpoints simples (hors $DENY)"
while read -r p; do get "$p" json >/dev/null; printf '  %s %s\n' "$(status)" "$p" >&2; done < "$TMP/simple_paths.txt"

########################################################################
# 2. Contenus : parcours récursif guidé par les réponses
########################################################################
CONTENTS_ROOTS=$(grep -E '/contents/?$' "$TMP/all_paths.txt" || true)
: > "$TMP/files.txt"; : > "$TMP/listing.tsv"
if [ -z "$CONTENTS_ROOTS" ]; then
  log "3/7 Aucun endpoint …/contents annoncé par /ccapi — parcours impossible."
else
  log "3/7 Parcours des contenus depuis : $(echo $CONTENTS_ROOTS)"
  : > "$TMP/visited.txt"
  queue=$(echo "$CONTENTS_ROOTS")
  ndirs=0
  while [ -n "$queue" ] && [ "$ndirs" -lt "$MAX_DIRS" ]; do
    dir=$(printf '%s\n' "$queue" | head -1); queue=$(printf '%s\n' "$queue" | sed 1d)
    [ -z "$dir" ] && continue
    grep -qxF "$dir" "$TMP/visited.txt" && continue
    echo "$dir" >> "$TMP/visited.txt"; ndirs=$((ndirs+1))

    t0=$(now); get "$dir" json >/dev/null; st=$(status); t1=$(now)
    extract_paths > "$TMP/children.txt"
    # HYPOTHÈSE (lib libshade/ccapi) : ?kind=number renvoie un nombre de pages, ?page=N pagine
    get "${dir}?kind=number" json >/dev/null; stn=$(status)
    pages=""
    if [ "$stn" = 200 ]; then
      pages=$(jq -r '[.. | objects | to_entries[] | select(.key|test("page";"i")) | .value | numbers][0] // empty' "$TMP/last_body" 2>/dev/null)
    fi
    if [ -n "$pages" ] && [ "$pages" -gt 1 ] 2>/dev/null; then
      for pg in $(seq 1 "$pages"); do
        get "${dir}?page=${pg}" json >/dev/null; extract_paths >> "$TMP/children.txt"
      done
      t1=$(now)
    fi
    nfiles=0; nsub=0
    while read -r c; do
      [ -z "$c" ] && continue; [ "$c" = "$dir" ] && continue
      if is_media "$c"; then echo "$c" >> "$TMP/files.txt"; nfiles=$((nfiles+1))
      elif [ "${c#"$dir"}" != "$c" ] || [ "${c#*contents}" != "$c" ]; then queue=$(printf '%s\n%s' "$queue" "$c"); nsub=$((nsub+1)); fi
    done < <(sort -u "$TMP/children.txt")
    dt=$(awk -v a="$t0" -v b="$t1" 'BEGIN{printf "%.3f", b-a}')
    printf '%s\t%s\t%s\t%s\t%s\t%s\n' "$dir" "$st" "$stn" "${pages:-}" "$nfiles" "$dt" >> "$TMP/listing.tsv"
    log "  $st $dir → $nfiles fichiers, $nsub sous-dossiers, pages=${pages:-?}, ${dt}s"
  done
fi
sort -u "$TMP/files.txt" -o "$TMP/files.txt"
cp "$TMP/files.txt" "$OUT/file-index.txt"
NFILES=$(wc -l < "$TMP/files.txt" | tr -d ' ')
log "  total : $NFILES fichiers média"

########################################################################
# 3. Variantes par fichier (thumbnail / display / info / original)
########################################################################
log "4/7 Variantes kind=… sur un échantillon par extension (HYPOTHÈSE : paramètre ?kind=)"
: > "$TMP/variants.tsv"
for ext in JPG CR3 MP4 MOV HIF; do
  f=$(grep -Ei "\.${ext}$" "$TMP/files.txt" | tail -1 || true)
  [ -z "$f" ] && continue
  for kind in info thumbnail display; do
    mode=binary; [ "$kind" = info ] && mode=json
    w=$(get "${f}?kind=${kind}" "$mode")
    printf '%s\t%s\t%s\n' "$ext" "$kind" "$w" >> "$TMP/variants.tsv"
    log "  $ext kind=$kind → $(status)"
  done
  w=$(get "$f" discard)   # original, jeté (pas de photo perso dans le dépôt)
  printf '%s\t%s\t%s\n' "$ext" "original" "$w" >> "$TMP/variants.tsv"
  log "  $ext original → $(status)"
done

########################################################################
# 4. Latence répétée (séquentielle, connexion neuve à chaque requête)
########################################################################
pick_files() { grep -Ei '\.(jpe?g|cr3)$' "$TMP/files.txt" | tail -n "$1"; }
: > "$TMP/seq.tsv"
if [ "$NFILES" -gt 0 ] && [ "$SKIP_LOAD" = 0 ]; then
  log "5/7 Latence séquentielle : 15 thumbnail + 10 display distincts"
  for kind in thumbnail display; do
    n=15; [ "$kind" = display ] && n=10
    pick_files "$n" | while read -r f; do
      w=$(get "${f}?kind=${kind}" discard); printf '%s\t%s\n' "$kind" "$w" >> "$TMP/seq.tsv"
    done
  done
  log "  Débit soutenu : 3 plus gros originaux"
  # sélection grossière : les CR3 en priorité (souvent les plus lourds)
  { grep -Ei '\.cr3$' "$TMP/files.txt"; grep -Ei '\.jpe?g$' "$TMP/files.txt"; } | tail -3 | while read -r f; do
    w=$(get "$f" discard); printf 'original\t%s\n' "$w" >> "$TMP/seq.tsv"
  done
fi

########################################################################
# 5. Montée en charge 1..MAXC (arrêt immédiat à la première erreur)
########################################################################
# Une requête = une ligne "code total connect ttfb size" (connexion neuve : pas de keep-alive)
one_req() {
  local a=(-s -g --max-time "$REQ_TIMEOUT" --connect-timeout 5 -o /dev/null -w '%{http_code}\t%{time_total}\t%{time_connect}\t%{time_starttransfer}\t%{size_download}\n')
  [ -n "$CURL_AUTH" ] && a+=(--digest -u "$CURL_AUTH")
  curl "${a[@]}" "$1" || true
}
export -f one_req

stats() { # stdin : lignes one_req ; args : wall_seconds → "n ok err p50 p95 max bytes thr_req thr_MBps codes"
  awk -v wall="$1" -F'\t' '
    { n++; codes[$1]++; if ($1==200){ok++; t[ok]=$2; b+=$5} else err++ }
    END{
      asort_n=ok; for(i=1;i<=ok;i++)for(j=i+1;j<=ok;j++)if(t[j]<t[i]){x=t[i];t[i]=t[j];t[j]=x}
      p50=(ok?t[int((ok-1)*0.50)+1]:0); p95=(ok?t[int((ok-1)*0.95)+1]:0); mx=(ok?t[ok]:0)
      cs=""; for(c in codes) cs=cs c "×" codes[c] " "
      printf "%d\t%d\t%d\t%.3f\t%.3f\t%.3f\t%d\t%.2f\t%.3f\t%s\n", n, ok, err+0, p50, p95, mx, b, (wall>0?ok/wall:0), (wall>0?b/wall/1048576:0), cs
    }'
}

ramp() { # ramp <label> <kind|original> <bg_original 0/1>
  local label="$1" kind="$2" bg="$3" c wall t0 t1 line rec bgpid=""
  for c in $(seq 1 "$MAXC"); do
    if [ "$kind" = original ]; then
      pick_files 200 | head -n "$c" > "$TMP/u.txt"   # c originaux en parallèle, 1 chacun
    else
      pick_files 200 | awk -v n="$REQS" '{a[NR]=$0} END{for(i=0;i<n;i++) print a[(i%NR)+1]}' > "$TMP/u.txt"
    fi
    [ -s "$TMP/u.txt" ] || { log "  pas de fichiers pour $label"; return; }
    sed -i.bak "s#^\(.*\)\$#${BASE}\1#" "$TMP/u.txt"
    [ "$kind" != original ] && sed -i.bak "s#\$#?kind=${kind}#" "$TMP/u.txt"
    if [ "$bg" = 1 ]; then
      bgf=$({ grep -Ei '\.cr3$' "$TMP/files.txt"; grep -Ei '\.jpe?g$' "$TMP/files.txt"; } | tail -1)
      ( while :; do one_req "${BASE}${bgf}" >/dev/null; done ) & bgpid=$!
      sleep 1
    fi
    t0=$(now)
    xargs -P "$c" -I{} bash -c 'one_req "$1"' _ {} < "$TMP/u.txt" > "$TMP/r.tsv"
    t1=$(now)
    [ -n "$bgpid" ] && { kill "$bgpid" 2>/dev/null; wait "$bgpid" 2>/dev/null; bgpid=""; }
    wall=$(awk -v a="$t0" -v b="$t1" 'BEGIN{printf "%.3f", b-a}')
    line=$(stats "$wall" < "$TMP/r.tsv")
    printf '%s\t%s\t%s\t%s\n' "$label" "$c" "$wall" "$line" >> "$TMP/ramp.tsv"
    log "  $label c=$c : $(printf '%s' "$line" | awk -F'\t' '{printf "ok=%s err=%s p50=%ss p95=%ss %.2f req/s %.2f MB/s [%s]", $2,$3,$4,$5,$8,$9,$10}')"
    if [ "$(printf '%s' "$line" | cut -f3)" != 0 ]; then
      log "  ERREURS à c=$c → arrêt de ce test, attente de récupération…"
      rec=$(wait_recovery)
      printf '%s\t%s\t%s\n' "$label" "$c" "$rec" >> "$TMP/recovery.tsv"
      log "  récupération : $rec s"
      return
    fi
    sleep 2   # laisse le boîtier respirer entre paliers
  done
}

: > "$TMP/ramp.tsv"; : > "$TMP/recovery.tsv"
if [ "$NFILES" -gt 0 ] && [ "$SKIP_LOAD" = 0 ]; then
  log "6/7 Montée en charge (connexions neuves, $REQS req/palier, 1..$MAXC)"
  alive || { log "boîtier injoignable avant la montée en charge"; }
  ramp thumbnail thumbnail 0
  alive && ramp display display 0
  alive && ramp "thumbnail+bg-original" thumbnail 1
  alive && ramp original original 0
  alive && log "  boîtier toujours joignable après les tests" || log "  ATTENTION : boîtier injoignable après les tests"
fi

########################################################################
# 6. Event polling (si annoncé)
########################################################################
POLL=$(grep -Ei 'event/polling' "$TMP/all_paths.txt" | tail -1 || true)
: > "$TMP/events.tsv"
if [ -n "$POLL" ]; then
  log "7/7 Event polling : $POLL"
  # HYPOTHÈSE : ?timeout=immediately pour un retour immédiat
  for q in "" "?timeout=immediately"; do
    w=$(get "${POLL}${q}" json); printf '%s\t%s\n' "${POLL}${q}" "$w" >> "$TMP/events.tsv"
    log "  ${q:-<sans paramètre>} → $(status) en $(printf '%s' "$w" | cut -f2)s"
  done
  if [ "$EVENT_TEST" = 1 ]; then
    log "  >>> DÉCLENCHEZ 2-3 PHOTOS dans les 30 s <<<"
    end=$(( $(date +%s) + 30 )); i=0
    while [ "$(date +%s)" -lt "$end" ]; do
      i=$((i+1)); w=$(get "${POLL}" binary)
      cp "$TMP/last_body" "$OUT/json/event_polling_live_$i.json" 2>/dev/null
      printf 'live-%s\t%s\n' "$i" "$w" >> "$TMP/events.tsv"; log "  événement $i → $(status) ($(printf '%s' "$w" | cut -f2)s)"
    done
  fi
else
  log "7/7 Aucun endpoint event/polling annoncé"
fi

########################################################################
# Rapport
########################################################################
tbl() { awk -F'\t' -v OFS=' | ' '{ $1=$1; print "| " $0 " |" }'; }
{
  echo "# Benchmarks CCAPI — mesures réelles"
  echo
  echo "- Date : $(date '+%Y-%m-%d %H:%M')  — boîtier : \`$BASE\`"
  echo "- Script : \`tools/ccapi-probe.sh\` (GET uniquement). Requêtes *sans keep-alive* : chaque mesure inclut l'établissement TCP (\`connect\`)."
  echo "- Modèle annoncé : $(jq -r '[.. | objects | (.productname? // .modelname? // empty)][0] // "?"' "$OUT"/json/*deviceinformation*.json 2>/dev/null | head -1)"
  echo "- Firmware : $(jq -r '[.. | objects | (.firmwareversion? // empty)][0] // "?"' "$OUT"/json/*deviceinformation*.json 2>/dev/null | head -1)"
  echo
  echo "## Endpoints annoncés par GET /ccapi"
  echo; echo '```'; cat "$TMP/all_paths.txt"; echo '```'
  echo
  echo "## Listing des dossiers"
  echo; echo "| dossier | HTTP | HTTP ?kind=number | pages | fichiers | durée (s) |"; echo "|---|---|---|---|---|---|"
  tbl < "$TMP/listing.tsv"
  echo
  echo "## Variantes par fichier"
  echo; echo "| ext | kind | HTTP | total (s) | connect (s) | TTFB (s) | octets | content-type |"; echo "|---|---|---|---|---|---|---|---|"
  tbl < "$TMP/variants.tsv"
  echo
  echo "## Latence séquentielle"
  echo; echo "| kind | n | ok | err | p50 (s) | p95 (s) | max (s) | octets moy. | MB/s moy. |"; echo "|---|---|---|---|---|---|---|---|---|"
  for k in thumbnail display original; do
    awk -F'\t' -v k="$k" '$1==k{n++; if($2==200){ok++; t[ok]=$3; b+=$6; r+=($3>0?$6/$3:0)} else err++}
      END{ if(!n) exit; for(i=1;i<=ok;i++)for(j=i+1;j<=ok;j++)if(t[j]<t[i]){x=t[i];t[i]=t[j];t[j]=x}
        printf "| %s | %d | %d | %d | %.3f | %.3f | %.3f | %d | %.2f |\n", k, n, ok, err+0,
          (ok?t[int((ok-1)*.5)+1]:0), (ok?t[int((ok-1)*.95)+1]:0), (ok?t[ok]:0), (ok?b/ok:0), (ok?r/ok/1048576:0) }' "$TMP/seq.tsv"
  done
  echo
  echo "## Montée en charge"
  echo; echo "| test | concurrence | durée (s) | n | ok | err | p50 (s) | p95 (s) | max (s) | octets | req/s | MB/s | codes HTTP |"
  echo "|---|---|---|---|---|---|---|---|---|---|---|---|---|"
  tbl < "$TMP/ramp.tsv"
  echo
  echo "## Récupération après erreur"
  echo; echo "| test | concurrence en erreur | temps de retour à 200 sur /ccapi (s) |"; echo "|---|---|---|"
  tbl < "$TMP/recovery.tsv"
  echo
  echo "## Event polling"
  echo; echo "| requête | HTTP | total (s) | connect | TTFB | octets | content-type |"; echo "|---|---|---|---|---|---|---|"
  tbl < "$TMP/events.tsv"
  echo
  echo "## Journal brut"
  echo; echo "Toutes les requêtes : \`$(basename "$OUT")/probe-log.tsv\`. En-têtes HTTP : \`$(basename "$OUT")/headers/\`."
} > "$REPORT"

rm -f "$TMP"/*.bak
log "Terminé. Échantillons : $OUT/  — rapport : $REPORT"
log "Vignettes/aperçus binaires dans $OUT/binary/ (ignorés par git : photos personnelles)."
