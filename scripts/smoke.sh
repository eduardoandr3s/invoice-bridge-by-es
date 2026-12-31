#!/usr/bin/env bash
# Runs against an isolated Compose project, including its own temporary volume.
set -euo pipefail
cd "$(dirname "$0")/.."
export COMPOSE_PROJECT_NAME="invoicebridge-test-$(openssl rand -hex 6)"
export ADMIN_SECRET=$(openssl rand -hex 24)
export READER_SECRET=$(openssl rand -hex 24)
export PLATFORM_SECRET=$(openssl rand -hex 24)
export DB_PASSWORD=$(openssl rand -hex 24)
export DELIVERY_MODE=http
# Plazos breves para el ensayo. La reserva debe superar los 4 s de un intento.
export DELIVERY_LEASE=8s
export DELIVERY_RETRY_DELAYS=1s,2s
export PROVIDER_SUCCESS_TOKEN=$(openssl rand -hex 24)
export PROVIDER_FAIL_TOKEN=$(openssl rand -hex 24)
export PROVIDER_RECOVER_TOKEN=$(openssl rand -hex 24)
trap 'docker compose down -v -t 3' EXIT
docker compose up --build -d
base=http://127.0.0.1:8080/api
for i in {1..120}; do
    if curl -q --noproxy '*' -fs http://127.0.0.1:8180/realms/bridge >/dev/null; then break; fi
    sleep 1
done
platform=$(scripts/token.sh platform)
admin=$(scripts/token.sh admin)
reader=$(scripts/token.sh reader)
authorized() {
    local token=$1
    shift
    curl -q --noproxy '*' -fsS -H @- "$@" <<<"Authorization: Bearer $token"
}
wait_api() {
    for i in {1..60}; do
        if authorized "$reader" "$base/companies" >/dev/null 2>&1; then return; fi
        sleep 1
    done
    echo "La API no responde" >&2
    return 1
}
wait_api
post_json() {
    authorized "${3:-$admin}" -H 'Content-Type: application/json' -d "$2" "$base/$1"
}
# El envío termina en segundo plano. Espera a que la factura llegue al estado y los intentos indicados.
expect_invoice() {
    local current
    for i in {1..200}; do
        current=$(authorized "$reader" "$base/invoices/$1" |
            python3 -c 'import json,sys; data=json.load(sys.stdin); print(data["status"], data["attempts"])')
        if [[ "$current" == "$2 $3" ]]; then echo "Factura $1: $current"; return; fi
        if [[ "$current" =~ ^(SENT|FAILED) ]]; then break; fi
        sleep 0.2
    done
    echo "Factura $1: se esperaba $2 $3 y está en $current" >&2
    return 1
}
post_json companies '{"name":"Demo"}' "$platform"
post_json customers '{"companyId":1,"name":"Cliente","email":"demo@example.org"}'
post_json invoices '{"customerId":1,"number":"F-001","amount":42.75}'
post_json invoices/1/send '{"provider":"RECOVER"}'
expect_invoice 1 SENT 2

# Two independent HTTP requests must serialize on the same PostgreSQL row.
post_json invoices '{"customerId":1,"number":"F-002","amount":18.50}'
ADMIN_TOKEN="$admin" python3 - "$base" <<'PY'
import concurrent.futures
import json
import os
import sys
import threading
import time
import urllib.error
import urllib.request
urllib.request.install_opener(urllib.request.build_opener(urllib.request.ProxyHandler({})))

base = sys.argv[1]
headers = {"Authorization": "Bearer " + os.environ["ADMIN_TOKEN"], "Content-Type": "application/json"}
start = threading.Barrier(2, timeout=10)


def send():
    request = urllib.request.Request(base + "/invoices/2/send", b'{"provider":"SUCCESS"}', headers)
    start.wait()
    try:
        with urllib.request.urlopen(request, timeout=15) as response:
            return response.status
    except urllib.error.HTTPError as error:
        return error.code


def get(path):
    with urllib.request.urlopen(urllib.request.Request(base + path, headers=headers), timeout=10) as response:
        return json.load(response)


with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
    requests = [pool.submit(send) for _ in range(2)]
    statuses = sorted(request.result() for request in requests)
assert statuses == [202, 409], statuses
deadline = time.monotonic() + 30
while (invoice := get("/invoices/2"))["status"] not in ("SENT", "FAILED") and time.monotonic() < deadline:
    time.sleep(0.2)
assert invoice["status"] == "SENT" and invoice["attempts"] == 1, invoice
attempts = [op for op in get("/operations") if op["resourceId"] == 2 and op["action"].startswith("SEND_")]
assert len(attempts) == 1 and attempts[0]["action"] == "SEND_SUCCESS_SENT", attempts
print("Concurrent requests:", statuses, "persisted attempts:", len(attempts))
PY

# Comprobar el cálculo por línea y su lectura tras la persistencia.
post_json invoices '{"customerId":1,"number":"F-003","lines":[
  {"description":"Servicio","quantity":2,"unitPrice":10,"discountPercent":10,"taxPercent":21},
  {"description":"Fracción","quantity":0.125,"unitPrice":0.40,"taxPercent":10}
]}' | python3 -c 'import json,sys; data=json.load(sys.stdin); assert data["amount"]==21.84 and "lines" not in data'
authorized "$reader" "$base/invoices/3" | python3 -c '
import json,sys
data=json.load(sys.stdin)
assert [line["amount"] for line in data["lines"]] == [21.78, 0.06]
assert data["totals"] == {"gross":20.05,"discount":2,"net":18.05,"tax":3.79,"amount":21.84}
print("Desglose verificado, total EUR", data["amount"])'

# Cada simulador guarda sus recibos. Deben coincidir con los que confirmó la API.
receipts() {
    docker compose exec -T "provider-$1" python -I -c '
import sqlite3
for row in sqlite3.connect("/data/receipts.db").execute("select key, receipt_id from receipt order by key"):
    print("|".join(row))'
}
confirmed() {
    docker compose exec -T db psql -U bridge -d bridge -Atc \
        "select idempotency_key, receipt_id from delivery where status='SENT' and gateway='HTTP' and provider='$1' order by idempotency_key::text"
}
check_receipts() {
    local alias=$1 expected=$2 remote
    remote=$(receipts "$alias")
    [[ "$remote" == "$(confirmed "${alias^^}")" ]] || { echo "Los recibos de $alias no coinciden" >&2; return 1; }
    [[ $(grep -c . <<<"$remote" || true) == "$expected" ]] || { echo "Recuento inesperado en $alias" >&2; return 1; }
}
wait_receipts() {
    for i in {1..50}; do
        if [[ $(receipts "$1" | wc -l) == "$2" ]]; then return; fi
        sleep 0.2
    done
    echo "$1 no ha guardado $2 recibos" >&2
    return 1
}
check_receipts success 1
check_receipts recover 1
check_receipts fail 0

# La caída de FAIL no afecta a SUCCESS y permite reenviar la factura por otro proveedor.
docker compose stop provider-fail
post_json invoices/3/send '{"provider":"FAIL"}'
expect_invoice 3 FAILED 3
post_json invoices/3/send '{"provider":"SUCCESS"}'
expect_invoice 3 SENT 4
check_receipts success 2

# Con el proveedor en pausa se agotan los plazos. Al reanudarlo acepta las llamadas que la API ya abandonó.
post_json invoices '{"customerId":1,"number":"F-004","amount":10}'
docker compose pause provider-success
post_json invoices/4/send '{"provider":"SUCCESS"}'
expect_invoice 4 FAILED 3
docker compose unpause provider-success
wait_receipts success 3
docker compose restart provider-success
docker compose up -d --wait --no-recreate provider-success
status=$(authorized "$admin" -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' \
    -d '{"provider":"RECOVER"}' "$base/invoices/4/send" 2>/dev/null || true)
[[ "$status" == 409 ]] || { echo "Se esperaba 409 al cambiar de proveedor: $status" >&2; exit 1; }
post_json invoices/4/send '{"provider":"SUCCESS"}'
expect_invoice 4 SENT 4
check_receipts success 3

# Caída real: la API muere durante la llamada y el proveedor acepta después. Al volver, recupera el recibo sola.
post_json invoices '{"customerId":1,"number":"F-005","amount":11}'
api=$(docker compose ps -q api)
docker compose pause provider-success
post_json invoices/5/send '{"provider":"SUCCESS"}'
expect_invoice 5 PROCESSING 0
docker kill "$api" >/dev/null
docker compose unpause provider-success
wait_receipts success 4
pending=$(docker compose exec -T db psql -U bridge -d bridge -Atc \
    "select i.status, i.attempts, d.receipt_id is null from invoice i join delivery d on d.invoice_id=i.id where i.id=5")
[[ "$pending" == "PROCESSING|0|t" ]] || { echo "Estado inesperado tras la caída: $pending" >&2; exit 1; }
docker compose up -d --no-recreate api
wait_api
expect_invoice 5 SENT 1
check_receipts success 4
echo "Entrega HTTP verificada con recibos conciliados y recuperación tras una caída"
