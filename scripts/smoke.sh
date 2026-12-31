#!/usr/bin/env bash
# Runs against an isolated Compose project, including its own temporary volume.
set -euo pipefail
cd "$(dirname "$0")/.."
export COMPOSE_PROJECT_NAME="invoicebridge-test-$(openssl rand -hex 6)"
export ADMIN_SECRET=$(openssl rand -hex 24)
export READER_SECRET=$(openssl rand -hex 24)
export PLATFORM_SECRET=$(openssl rand -hex 24)
export DB_PASSWORD=$(openssl rand -hex 24)
trap 'docker compose down -v' EXIT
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
for i in {1..60}; do
    if authorized "$reader" "$base/companies" >/dev/null; then
        break
    fi
    sleep 1
done
post_json() {
    authorized "${3:-$admin}" -H 'Content-Type: application/json' -d "$2" "$base/$1"
}
post_json companies '{"name":"Demo"}' "$platform"
post_json customers '{"companyId":1,"name":"Cliente","email":"demo@example.org"}'
post_json invoices '{"customerId":1,"number":"F-001","amount":42.75}'
post_json invoices/1/send '{"provider":"RECOVER"}'
authorized "$reader" "$base/invoices/1" |
    python3 -c 'import json,sys; data=json.load(sys.stdin); assert data["status"]=="SENT" and data["attempts"]==2, data; print(data)'

# Two independent HTTP requests must serialize on the same PostgreSQL row.
post_json invoices '{"customerId":1,"number":"F-002","amount":18.50}'
ADMIN_TOKEN="$admin" python3 - "$base" <<'PY'
import concurrent.futures
import json
import os
import sys
import threading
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
assert statuses == [200, 409], statuses
invoice = get("/invoices/2")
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
