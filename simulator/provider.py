"""Proveedor simulado. Acepta entregas idempotentes en POST /deliveries y conserva los recibos en SQLite."""
import hashlib
import hmac
import json
import os
import re
import signal
import sqlite3
import sys
import uuid
from contextlib import closing
from decimal import Decimal
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

# Sobra para el documento y acota el anidamiento JSON, que agotaría la pila de los hilos en Alpine.
MAX_BODY = 4 * 1024
FIELDS = {"invoiceId", "number", "amount", "currency"}


class Rejected(Exception):
    def __init__(self, status):
        self.status = status


class Store:
    def __init__(self, path):
        self.path = path
        with closing(self.connect()) as db:
            db.execute("create table if not exists receipt (key text primary key, content text not null,"
                       " receipt_id text not null unique)")
            db.execute("create table if not exists failed_once (key text primary key)")

    def connect(self):
        return sqlite3.connect(self.path, timeout=2, isolation_level=None)

    def deliver(self, mode, key, content):
        """Devuelve el estado HTTP y el recibo. El bloqueo de escritura ordena las peticiones simultáneas."""
        with closing(self.connect()) as db:
            db.execute("begin immediate")
            known = db.execute("select content, receipt_id from receipt where key = ?", (key,)).fetchone()
            if known:
                db.execute("rollback")
                return (200, known[1]) if known[0] == content else (409, None)
            if mode == "FAIL":
                db.execute("rollback")
                return 503, None
            if mode == "RECOVER":
                first = db.execute("insert or ignore into failed_once values (?)", (key,)).rowcount
                if first:
                    db.execute("commit")
                    return 503, None
            receipt = str(uuid.uuid4())
            db.execute("insert into receipt values (?, ?, ?)", (key, content, receipt))
            db.execute("commit")
            return 201, receipt


def fingerprint(raw):
    """Valida el documento y resume su contenido con independencia del formato JSON."""
    try:
        document = json.loads(raw, parse_float=Decimal, parse_int=Decimal)
        if not isinstance(document, dict) or set(document) != FIELDS:
            raise Rejected(422)
        invoice, number, amount, currency = (document[f] for f in ("invoiceId", "number", "amount", "currency"))
        valid = (is_uuid(invoice) and isinstance(number, str) and 0 < len(number) <= 50
                 and isinstance(amount, Decimal) and 0 < amount < 10 ** 12
                 and amount == amount.quantize(Decimal("0.01")) and currency == "EUR")
    except (ValueError, ArithmeticError, RecursionError):
        raise Rejected(422) from None
    if not valid:
        raise Rejected(422)
    canonical = json.dumps([invoice, number, str(amount.quantize(Decimal("0.01"))), currency])
    return hashlib.sha256(canonical.encode()).hexdigest()


def is_uuid(value):
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}", value) is not None


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "provider"
    sys_version = ""
    timeout = 5

    def do_POST(self):
        try:
            status, receipt = self.receive()
        except Rejected as error:
            status, receipt = error.status, None
        self.answer(status, receipt)

    def receive(self):
        if self.path != "/deliveries":
            raise Rejected(404)
        expected = "Bearer " + self.server.token
        if not hmac.compare_digest(self.headers.get("Authorization", "").encode(), expected.encode()):
            raise Rejected(401)
        if self.headers.get_content_type() != "application/json":
            raise Rejected(415)
        length = self.headers.get("Content-Length", "")
        if not re.fullmatch(r"[0-9]{1,9}", length):
            raise Rejected(411)
        if int(length) > MAX_BODY:
            raise Rejected(413)
        key = self.headers.get("Idempotency-Key", "")
        if not is_uuid(key):
            raise Rejected(400)
        return self.server.store.deliver(self.server.mode, key, fingerprint(self.rfile.read(int(length))))

    def answer(self, status, receipt):
        body = json.dumps({"receiptId": receipt}).encode() if receipt else b""
        self.send_response(status)
        if body:
            self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, format, *args):
        # Solo modo y estado. El método, la ruta y las cabeceras proceden del cliente.
        pass

    def log_request(self, code="-", size="-"):
        print(f"{self.server.mode} {int(code)}", file=sys.stderr, flush=True)


class Server(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 128


def main():
    mode, token = os.environ["MODE"], os.environ["TOKEN"]
    if mode not in ("SUCCESS", "FAIL", "RECOVER") or not token:
        sys.exit("Configura MODE con SUCCESS, FAIL o RECOVER y un TOKEN")
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    server = Server(("", 8080), Handler)
    server.mode, server.token, server.store = mode, token, Store("/data/receipts.db")
    server.serve_forever()


if __name__ == "__main__":
    main()
