"""
ClearCore test framework — conftest v5.
Each test suite uses its own dedicated card UUID to avoid cross-suite velocity blocking.
"""
import json, os
from pathlib import Path
import pytest, requests

BASE_URL    = os.environ.get("CLEARCORE_BASE_URL", "http://localhost:8080")
SCHEMAS_DIR = Path(__file__).parent.parent / "schemas"

# Seeded cards
CARD_EXPIRED  = "e5f6a7b8-c9d0-1234-efab-345678901234"
CARD_VELOCITY = "f6a7b8c9-d0e1-2345-fabc-456789012345"  # CARD_RICH — used for velocity tests only

# Dedicated per-suite cards (inserted via insert_test_cards.sql)
CARD_AUTH      = "a0000001-0000-0000-0000-000000000001"
CARD_LIFECYCLE = "a0000002-0000-0000-0000-000000000002"
CARD_CONTRACTS = "a0000003-0000-0000-0000-000000000003"
CARD_FRAUD     = "a0000004-0000-0000-0000-000000000004"
CARD_RATE      = "a0000005-0000-0000-0000-000000000005"

MERCHANT_AMAZON   = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
MERCHANT_FLIPKART = "b2c3d4e5-f6a7-8901-bcde-f12345678901"
MERCHANT_SWIGGY   = "c3d4e5f6-a7b8-9012-cdef-123456789012"

VALID_CVV       = "123"
APPROVAL_STATUS = 201
DECLINE_STATUS  = 422


class ClearCoreClient:
    def __init__(self, base_url):
        self.base_url = base_url.rstrip("/")
        self.session  = requests.Session()
        self.session.headers.update({"Content-Type":"application/json","Accept":"application/json"})

    def post(self, path, **kw): return self.session.post(f"{self.base_url}{path}", **kw)
    def get(self, path, **kw):  return self.session.get(f"{self.base_url}{path}", **kw)

    def authorize(self, payload, idempotency_key=None):
        h = {"X-Idempotency-Key": idempotency_key} if idempotency_key else {}
        return self.post("/api/v1/transactions/authorize", json=payload, headers=h)

    def capture(self, txn_id, amount=None):
        return self.post(f"/api/v1/transactions/{txn_id}/capture", json={"amount":amount} if amount else {})

    def reverse(self, txn_id, amount=None):
        return self.post(f"/api/v1/transactions/{txn_id}/reverse", json={"amount":amount} if amount else {})

    def refund(self, txn_id, amount=None):
        return self.reverse(txn_id, amount)

    def get_transaction(self, txn_id):
        return self.get(f"/api/v1/transactions/{txn_id}")


def unwrap(res):
    body = res.json()
    if isinstance(body, dict) and body.get("data") is not None:
        return body["data"]
    return body


@pytest.fixture(scope="session")
def client(): return ClearCoreClient(BASE_URL)

@pytest.fixture(scope="session")
def base_url(): return BASE_URL


def make_payload(card_id=CARD_AUTH, merchant_id=MERCHANT_AMAZON,
                 amount=10000, currency="INR", cvv=VALID_CVV):
    return {"cardId":card_id,"merchantId":merchant_id,
            "amount":amount,"currency":currency,"cvv":cvv}

# make_auth_payload alias kept for compatibility
make_auth_payload = make_payload

@pytest.fixture
def valid_card():             return make_payload(card_id=CARD_AUTH)

@pytest.fixture
def valid_card_factory():
    def _f(**ov):
        b = make_payload(card_id=CARD_AUTH); b.update(ov); return b
    return _f

@pytest.fixture
def expired_card():           return make_payload(card_id=CARD_EXPIRED)
@pytest.fixture
def bad_cvv_card():           return make_payload(card_id=CARD_AUTH, cvv="000")
@pytest.fixture
def insufficient_funds_card():return make_payload(card_id=CARD_AUTH, amount=9999999999)
@pytest.fixture
def high_amount_card():       return make_payload(card_id=CARD_FRAUD, amount=50000000)

def load_schema(name):
    with open(SCHEMAS_DIR/name) as f: return json.load(f)

@pytest.fixture(scope="session")
def authorize_schema():   return load_schema("authorize_response.json")
@pytest.fixture(scope="session")
def transaction_schema(): return load_schema("transaction.json")
@pytest.fixture(scope="session")
def error_schema():       return load_schema("error_response.json")
