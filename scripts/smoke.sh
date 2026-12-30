#!/usr/bin/env bash
# Runs against an isolated Compose project, including its own temporary volume.
set -euo pipefail
cd "$(dirname "$0")/.."
export COMPOSE_PROJECT_NAME="invoicebridge-test-$(openssl rand -hex 6)"
export ADMIN_PASSWORD=$(openssl rand -hex 24)
export READER_PASSWORD=$(openssl rand -hex 24)
export DB_PASSWORD=$(openssl rand -hex 24)
trap 'docker compose down -v' EXIT
docker compose up --build -d
base=http://127.0.0.1:8080/api
for i in {1..60}; do
    if curl -fs -u "reader:$READER_PASSWORD" "$base/companies" >/dev/null; then
        break
    fi
    sleep 1
done
post_json() {
    curl -fsS -u "admin:$ADMIN_PASSWORD" -H 'Content-Type: application/json' -d "$2" "$base/$1"
}
post_json companies '{"name":"Demo"}'
post_json customers '{"companyId":1,"name":"Cliente","email":"demo@example.org"}'
post_json invoices '{"customerId":1,"number":"F-001","amount":42.75}'
post_json invoices/1/send '{"provider":"RECOVER"}'
curl -fsS -u "reader:$READER_PASSWORD" "$base/invoices/1" |
    python3 -c 'import json,sys; data=json.load(sys.stdin); assert data["status"]=="SENT" and data["attempts"]==2, data; print(data)'
