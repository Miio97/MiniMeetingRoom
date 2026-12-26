#!/usr/bin/env bash
# Run from deployment/backend on VPS01 after sync-keys.py and the public TURN checks.
set -euo pipefail
umask 077
turn=${1:?Usage: bash enable-ice.sh TURN_HOST WEB_HOST}
web=${2:?Missing WEB_HOST}
if [[ ! $turn =~ ^[a-zA-Z0-9.-]+$ || ! $web =~ ^[a-zA-Z0-9.-]+$ || $web == "$turn" ]]; then
    echo "Expected two different hostnames without URL schemes." >&2
    exit 1
fi

cfg=config/server.properties
compose=(sudo -n docker compose)
[[ -f $cfg && ! -L $cfg && $(stat -c '%u:%g:%a' "$cfg") == "$(id -u):10001:640" ]] ||
    { echo "Check backend directory and server.properties permissions."; exit 1; }
grep -Eq '^monitor\.key\.stun=[a-fA-F0-9]{64}$' "$cfg" ||
    { echo "Missing monitor.key.stun. Run sync-keys.py first."; exit 1; }
"${compose[@]}" exec -T backend sh -ec '
    test "${#MMR_TURN_SECRET}" -ge 32 &&
    test -z "${MMR_STUN_URLS+x}${MMR_TURN_URLS+x}"
' </dev/null || { echo "Check backend environment for missing secret or ICE overrides."; exit 1; }

healthy() {
    curl -fs --max-time 4 "https://$web/api/v1/health" | grep -q '"status":"ok"'
}
healthy || { echo "Public API unavailable before update. Stopping."; exit 1; }

rooms=$("${compose[@]}" exec -T mysql bash -ec '
    mysql --defaults-extra-file=<(printf "[client]\npassword=%s\n" "$MYSQL_PASSWORD") \
        --user="$MYSQL_USER" --database="$MYSQL_DATABASE" -Ns
' <<'SQL'
SELECT COUNT(*) FROM Phong_Hop WHERE Trang_Thai <> 'DA_DONG' OR Trang_Thai IS NULL;
SQL
)
echo "Open rooms: $rooms"
[[ $rooms == 0 ]] || { echo "No changes. Wait for all rooms to close."; exit 1; }

backup=$(mktemp -d ../../pre-ice-XXXXXXXX)
cp "$cfg" "$backup/server.properties"
echo "Backup: $(realpath "$backup/server.properties")"
awk '!/^[[:space:]]*(stun|turn)\.urls[[:space:]]*[:=]/' "$cfg" > "$backup/next"
cat >> "$backup/next" <<EOF
stun.urls=stun:$turn:3478
turn.urls=turn:$turn:3478?transport=udp,turn:$turn:3478?transport=tcp,turns:$turn:5349?transport=tcp
EOF
if cmp -s "$cfg" "$backup/next"; then
    echo "ICE settings already present. Backend not restarted."
    exit 0
fi
sudo -n chgrp 10001 "$backup/next"
chmod 640 "$backup/next"
cmp -s "$cfg" "$backup/server.properties" || { echo "Concurrent configuration change. Stopping."; exit 1; }

restart_backend() {
    "${compose[@]}" restart --no-deps backend </dev/null || return 1
    for attempt in {1..20}; do
        if healthy; then return 0; fi
        sleep 1
    done
    return 1
}

mv "$backup/next" "$cfg"
if ! restart_backend; then
    echo "Update failed. Restoring previous configuration."
    sudo -n install -o "$(id -u)" -g 10001 -m 640 "$backup/server.properties" "$cfg"
    if restart_backend; then
        echo "Previous configuration restored, API OK."
    else
        echo "Previous configuration restored. Check the backend service."
    fi
    exit 1
fi
echo "ICE configuration installed. Public API OK."
"${compose[@]}" ps --format '{{.Name}} {{.Status}}'
