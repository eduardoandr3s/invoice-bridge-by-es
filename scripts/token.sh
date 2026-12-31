#!/usr/bin/env bash
# Solo para los clientes sintéticos del realm local.
set -euo pipefail
case "${1:-}" in
    platform) secret=${PLATFORM_SECRET:?} ;;
    admin) secret=${ADMIN_SECRET:?} ;;
    reader) secret=${READER_SECRET:?} ;;
    *) echo "Uso: $0 platform|admin|reader" >&2; exit 2 ;;
esac
printf '%s' "$secret" | curl -q --noproxy '*' -fsS --data-urlencode client_secret@- \
    -d "grant_type=client_credentials&client_id=$1" \
    http://127.0.0.1:8180/realms/bridge/protocol/openid-connect/token |
    python3 -c 'import json,sys; print(json.load(sys.stdin)["access_token"])'
