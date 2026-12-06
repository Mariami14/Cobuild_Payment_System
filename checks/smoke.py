"""Run against a fresh, local Natsilo demo. Use --reset to authorize resetting its data."""
import argparse
import json
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone

BASE = "http://127.0.0.1"
SERVICE = "demo-local-service-token"
DEMO = [("BP-01", 1), ("OF-01", 1), ("SP-01", 4)]


def request(path, data=None, method=None, port=8080, headers=None, status=200):
    url = f"{BASE}:{port}{path}"
    body = None if data is None else json.dumps(data).encode()
    req = urllib.request.Request(
        url, data=body, method=method or ("POST" if data is not None else "GET"),
        headers={"Accept": "application/json", "Content-Type": "application/json", **(headers or {})},
    )
    try:
        with urllib.request.urlopen(req, timeout=24) as response:
            code, payload = response.status, json.load(response)
    except urllib.error.HTTPError as response:
        code, payload = response.code, json.load(response)
    assert code == status, (path, code, payload)
    return payload


def wait(path, predicate, seconds=16):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        result = request(path)
        if predicate(result):
            return result
        time.sleep(.2)
    raise AssertionError((path, result))


def reset():
    for attempt in range(30):
        try:
            request("/api/demo/reset", {})
            return
        except AssertionError as failure:
            if "ORDERS_IN_PROGRESS" not in str(failure) or attempt==29:
                raise
            time.sleep(.2)


def search(lines, **params):
    task = request("/api/tasks", {})
    path = f"/api/tasks/{task['id']}"
    request(path + "/search", {"lines": [{"code": c, "quantity": q} for c, q in lines], **params})
    results = wait(path + "/search", lambda r: r["status"] == "DONE")
    return path, results


def confirm(path, review, expected=200, **options):
    return request(path + "/confirm", {
        "reviewId": review["reviewId"], "idempotencyKey": review["reviewId"], **options
    }, status=expected)


def end(path):
    return wait(path, lambda t: t.get("orders") and all(
        order["paymentStatus"] not in {"CREATED", "PAYMENT_PENDING"} for order in t["orders"]
    ))


def assert_error(result, code):
    assert result.get("message") == code, result


def test_buyer():
    reset()
    path, result = search(DEMO, budget=8500, deadlineDays=3)
    assert len(result["selection"]) == 3
    review = request(path + "/review", {})
    assert review["total"] == 8400 and len(review["groups"]) == 3
    assert request("/api/orders") == [] and request("/api/balance")["available"] == 50000
    with ThreadPoolExecutor(2) as pool:
        confirmations = list(pool.map(lambda _: confirm(path, review), range(2)))
    assert {c["correlationId"] for c in confirmations} == {confirmations[0]["correlationId"]}
    task = end(path)
    assert task["status"] == "COMPLETED" and len(task["orders"]) == 3, [(order["merchantId"], order["paymentStatus"]) for order in task["orders"]]
    assert request("/api/balance")["available"] == 41600
    order = task["orders"][0]
    request("/api/demo/chaos", {"merchantId": order["merchantId"], "mode": "REFUND_PENDING"})
    refund_path = f"/api/orders/{order['id']}/refund"
    assert request(refund_path, {})["paymentStatus"] == "REFUND_PENDING"
    request("/api/demo/chaos", {"merchantId": order["merchantId"], "mode": "NONE"})
    wait(f"/api/orders/{order['id']}", lambda o: o["paymentStatus"] == "REFUNDED")
    assert request(refund_path, {})["paymentStatus"] == "REFUNDED"
    assert request("/api/balance")["available"] == 41600 + order["total"]

    reset()
    request("/api/demo/balance", {"amount": 1000})
    path, _ = search([("BP-01", 1)])
    review = request(path + "/review", {})
    assert review["overBudgetBy"] is None and review["shortfall"] == 2600
    assert_error(confirm(path, review, expected=409), "INSUFFICIENT_FUNDS")
    movement = request("/api/balance/topups", {"amount": 5000})
    assert movement["status"] == "PENDING" and request("/api/balance")["available"] == 1000
    request(f"/api/balance/topups/{movement['id']}/confirm", {})
    request(f"/api/balance/topups/{movement['id']}/confirm", {})
    assert request("/api/balance")["available"] == 6000
    review = request(path + "/review", {})
    request("/api/demo/merchant/A", {"offerId": "A-1", "price": 3500})
    assert_error(confirm(path, review, expected=409), "PRICE_CHANGED")
    wait(path + "/search", lambda r: r["status"] == "DONE")
    assert request(path + "/review", {})["total"] == 3900
    assert request("/api/orders") == []

    reset()
    request("/api/demo/merchant/C", {"mode": "SLOW"})
    path, result = search([("BP-01",1),("OF-01",1),("SP-01",1),("AF-01",1),("WB-01",1),("XX-01",1)], allowPartial=True)
    assert len(result["results"]) == 6 and result["merchants"]["C"]["status"] == "TIMEOUT", result
    assert [len(row["offers"]) for row in result["results"]][-1] == 0
    review = request(path + "/review", {})
    assert review["missingCodes"] == ["XX-01"]
    assert_error(confirm(path, review, expected=409), "PARTIAL_CONSENT_REQUIRED")
    request("/api/demo/chaos", {"merchantId": "B", "mode": "FAIL_NEXT"})
    confirm(path, review, partialConsent=True)
    task = end(path)
    assert task["status"] == "PARTIAL"
    assert {o["paymentStatus"] for o in task["orders"]} == {"PAID", "FAILED"}

    reset()
    request("/api/demo/merchant/C", {"mode": "HOSTILE"})
    path, result = search(DEMO, vin="DEMO-VIN")
    assert not any("description" in offer for row in result["results"] for offer in row["offers"])
    corr = request(path)["correlationId"]
    audit = request("/api/audit/" + corr, port=8090, headers={"X-Service-Token": SERVICE})
    assert {event["type"] for event in audit} >= {"UNTRUSTED_DESCRIPTION_DROPPED", "UNEXPECTED_FIELD_REJECTED"}
    request("/api/demo/chaos", {"merchantId": "A", "mode": "TIMEOUT_AFTER_COMMIT"})
    request("/api/demo/chaos", {"merchantId": "B", "mode": "DUPLICATE_CALLBACK"})
    confirmed = confirm(path, request(path + "/review", {}))
    assert confirmed["status"] == "PROCESSING"
    final = end(path)
    assert final["status"] == "COMPLETED"
    trail = request("/api/audit/" + corr, port=8090, headers={"X-Service-Token": SERVICE})
    kinds = {event["type"] for event in trail}
    assert kinds >= {"PLAN_RECEIVED", "MANDATE_SIGNED", "MANDATE_APPROVED", "TOKEN_ISSUED", "PAYMENT_STARTED",
                     "PAYMENT_SUCCEEDED", "STATUS_UNKNOWN", "RECONCILED"}, kinds
    assert all("token" not in event and "recId" not in event for event in trail)
    assert request("/api/balance")["available"] == 41600
    assert len([m for m in request("/api/balance")["movements"] if m["type"] == "DEBIT"]) == 3

    reset()
    request("/api/demo/chaos", {"merchantId": "A", "mode": "TIMEOUT_AFTER_COMMIT"})
    path, _ = search(DEMO)
    confirm(path, request(path + "/review", {}))
    wait(path, lambda t: any(o["merchantId"] == "A" and o["paymentStatus"] == "PAYMENT_PENDING" for o in t["orders"]))
    request(path + "/stop", {})
    task = end(path)
    assert task["status"] == "STOPPED"
    assert [o["paymentStatus"] for o in task["orders"] if o["merchantId"] != "A"] == ["STOPPED", "STOPPED"]
    assert request("/api/balance")["available"] == 46400


def test_bank():
    reset()
    service = {"X-Service-Token": SERVICE}
    bank_key = {"apikey": "demo-api-key"}
    tokens = {}
    for merchant in ("A", "B"):
        form = urllib.parse.urlencode({"client_id": merchant, "client_secret": "demo-client-secret"}).encode()
        req = urllib.request.Request(BASE + ":8091/v1/tpay/access-token", data=form,
            headers={**bank_key, "Content-Type": "application/x-www-form-urlencoded"})
        with urllib.request.urlopen(req) as response:
            tokens[merchant] = json.load(response)["access_token"]

    def charge(ref, token, amount=1, merchant="A", status=200):
        return request("/v1/tpay/payments/execution", {"recId": token, "merchantPaymentId": ref, "money": {
            "currency": "GEL", "amount": amount
        }}, port=8091, headers={**bank_key, "Authorization": "Bearer " + tokens[merchant]}, status=status)

    def issue(seconds=30):
        ref = "A-" + str(uuid.uuid4())
        expiry = (datetime.now(timezone.utc) + timedelta(seconds=seconds)).isoformat()
        token = request("/internal/tokens", {"merchantId": "A", "merchantPaymentId": ref, "total": 100,
            "expiresAt": expiry, "correlationId": "smoke"}, port=8091, headers=service)["token"]
        return ref, token

    ref, token = issue()
    assert_error(charge(ref, "missing", status=403), "TOKEN_UNKNOWN")
    assert_error(charge(ref, token, merchant="B", status=403), "TOKEN_WRONG_MERCHANT")
    assert_error(charge(ref, token, amount=1.01, status=409), "TOKEN_LIMIT_EXCEEDED")
    assert_error(charge(ref, token, amount=0.001, status=400), "INVALID_AMOUNT")
    with ThreadPoolExecutor(2) as pool:
        results = list(pool.map(lambda _: charge(ref, token), range(2)))
    assert results[0]["payId"] == results[1]["payId"]
    ledger = request("/api/balance")
    assert ledger["available"] == 49900
    assert len([m for m in ledger["movements"] if m["type"] == "DEBIT"]) == 1
    ref, token = issue()
    request(f"/internal/tokens/{token}/revoke", {}, port=8091, headers=service)
    assert_error(charge(ref, token, status=409), "TOKEN_REVOKED")
    ref, token = issue(seconds=.5)
    time.sleep(.8)
    assert_error(charge(ref, token, status=409), "TOKEN_EXPIRED")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reset", action="store_true", help="Clear and reseed the local demo during checks")
    if not parser.parse_args().reset:
        parser.error("--reset is required because the checks reset demo data")
    for port in (8080, 8081, 8082, 8083, 8090, 8091):
        assert request("/actuator/health", port=port)["status"] == "UP"
    test_buyer()
    test_bank()
    reset()
    print("PASS: six health checks, MCP search, balance, checkout, idempotency, refund, partial, firewall, reconcile, Stop, token controls.")
