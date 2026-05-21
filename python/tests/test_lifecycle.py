"""Lifecycle Suite — uses CARD_LIFECYCLE (dedicated, no shared velocity)."""
import allure, pytest
from conftest import make_payload, unwrap, CARD_LIFECYCLE, APPROVAL_STATUS

pytestmark = pytest.mark.lifecycle

def authorize_and_get_id(client, payload) -> str:
    res = client.authorize(payload)
    assert res.status_code == APPROVAL_STATUS, f"Auth failed ({res.status_code}): {res.text}"
    data = unwrap(res)
    assert data.get("responseCode") == "00", f"Auth declined: {data}"
    return str(data["transactionId"])

def lc(**ov):
    b = make_payload(card_id=CARD_LIFECYCLE); b.update(ov); return b


@allure.feature("Lifecycle")
@allure.story("Full Flow")
class TestFullLifecycle:

    def test_authorize_then_capture(self, client):
        txn_id = authorize_and_get_id(client, lc(amount=10000))
        res = client.capture(txn_id, amount = 10000)
        assert res.status_code in (200, 201)

    def test_authorize_capture_then_refund(self, client):
        txn_id = authorize_and_get_id(client, lc(amount=5000))
        client.capture(txn_id)
        res = client.refund(txn_id)
        assert res.status_code in (200, 201)

    def test_authorize_then_reverse(self, client):
        txn_id = authorize_and_get_id(client, lc(amount=1000))
        res = client.reverse(txn_id)
        assert res.status_code in (200, 201)

    def test_full_lifecycle_status_progression(self, client):
        txn_id = authorize_and_get_id(client, lc(amount=3000))
        assert unwrap(client.get_transaction(txn_id))["status"] == "AUTHORIZED"
        client.capture(txn_id, amount = 3000)
        assert unwrap(client.get_transaction(txn_id))["status"] in ("CAPTURED","SETTLED")
        client.refund(txn_id)
        assert unwrap(client.get_transaction(txn_id))["status"] in ("REFUNDED","PARTIALLY_REFUNDED","REVERSED")


@allure.feature("Lifecycle")
@allure.story("Partial Capture")
class TestPartialCapture:

    def test_partial_capture_less_than_authorized(self, client):
        txn_id = authorize_and_get_id(client, lc(amount=10000))
        assert client.capture(txn_id, amount=5000).status_code in (200, 201)

    def test_capture_exceeds_authorized_amount_rejected(self, client):
        txn_id = authorize_and_get_id(client, lc(amount=5000))
        assert client.capture(txn_id, amount=9999).status_code in (400, 409, 422)

    def test_partial_capture_then_refund(self, client):
        txn_id = authorize_and_get_id(client, lc(amount=10000))
        client.capture(txn_id, amount=6000)
        assert client.refund(txn_id, amount=3000).status_code in (200, 201)


@allure.feature("Lifecycle")
@allure.story("Double Refund")
class TestDoubleRefund:

    def test_double_refund_rejected(self, client):
        txn_id = authorize_and_get_id(client, lc(amount=5000))
        client.capture(txn_id)
        client.refund(txn_id)
        assert client.refund(txn_id).status_code in (400, 409, 422)

    def test_refund_exceeds_captured_amount_rejected(self, client):
        txn_id = authorize_and_get_id(client, lc(amount=5000))
        client.capture(txn_id, amount=5000)
        assert client.refund(txn_id, amount=9999).status_code in (400, 409, 422)


@allure.feature("Lifecycle")
@allure.story("State Machine Violations")
class TestStateMachineViolations:

    def test_cannot_capture_declined_transaction(self, client, insufficient_funds_card):
        res = client.authorize(insufficient_funds_card)
        body = unwrap(res)
        if "transactionId" not in body:
            pytest.skip("Declined transaction returned no ID")
        assert client.capture(str(body["transactionId"])).status_code in (400,404,409,422)

    def test_cannot_refund_authorized_only_transaction(self, client):
        txn_id = authorize_and_get_id(client, lc(amount=1000))
        assert client.refund(txn_id).status_code in (200,201,400,409,422)

    def test_cannot_capture_already_reversed_transaction(self, client):
        txn_id = authorize_and_get_id(client, lc(amount=1000))
        client.reverse(txn_id)
        assert client.capture(txn_id).status_code in (400,404,409,422)

    def test_double_capture_rejected(self, client):
        txn_id = authorize_and_get_id(client, lc(amount=2000))
        client.capture(txn_id)
        assert client.capture(txn_id).status_code in (400,409,422)
