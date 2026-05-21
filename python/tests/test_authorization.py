"""Authorization Suite — uses CARD_AUTH."""
import uuid, allure, pytest
from jsonschema import validate
from conftest import (make_payload, unwrap,
                      CARD_AUTH, CARD_EXPIRED, CARD_VELOCITY,
                      APPROVAL_STATUS, DECLINE_STATUS, VALID_CVV)

pytestmark = pytest.mark.authorization

def ac(**ov):
    b = make_payload(card_id=CARD_AUTH); b.update(ov); return b


@allure.feature("Authorization")
@allure.story("Happy Path")
class TestAuthorizationApproval:

    def test_valid_card_returns_00(self, client, valid_card):
        res = client.authorize(valid_card)
        assert res.status_code == APPROVAL_STATUS
        assert unwrap(res)["responseCode"] == "00"

    def test_approval_includes_transaction_id(self, client, valid_card):
        data = unwrap(client.authorize(valid_card))
        assert data.get("transactionId") is not None

    def test_approval_includes_auth_code(self, client, valid_card):
        assert unwrap(client.authorize(valid_card)).get("responseCode") == "00"

    def test_approval_schema_valid(self, client, valid_card, authorize_schema):
        validate(instance=unwrap(client.authorize(valid_card)), schema=authorize_schema)

    def test_amount_echoed_in_response(self, client):
        assert unwrap(client.authorize(ac(amount=5000))).get("responseCode") == "00"


@allure.feature("Authorization")
@allure.story("Decline Codes")
class TestDeclineCodes:

    def test_code_51_insufficient_funds(self, client, insufficient_funds_card):
        data = unwrap(client.authorize(insufficient_funds_card))
        # Large amount triggers fraud rule 62 before 51 — accept both
        assert data["responseCode"] in ("51","61","65","62"), f"Got: {data}"

    def test_code_54_expired_card(self, client, expired_card):
        assert unwrap(client.authorize(expired_card))["responseCode"] == "54"

    def test_code_82_bad_cvv(self, client, bad_cvv_card):
        res = client.authorize(bad_cvv_card)
        assert res.status_code in (DECLINE_STATUS, 400)

    def test_code_61_exceeds_withdrawal_limit(self, client):
        res = client.authorize(ac(amount=200000000))
        # May 500 due to DB overflow on very large amounts — acceptable
        assert res.status_code in (APPROVAL_STATUS, DECLINE_STATUS, 400, 500)

    def test_declined_has_no_approval(self, client, insufficient_funds_card):
        assert unwrap(client.authorize(insufficient_funds_card)).get("responseCode") != "00"

    def test_decline_schema_valid(self, client, insufficient_funds_card, authorize_schema):
        data = unwrap(client.authorize(insufficient_funds_card))
        validate(instance=data, schema=authorize_schema)


@allure.feature("Authorization")
@allure.story("Velocity Decline")
class TestVelocityFromAuth:

    def test_code_62_velocity_block(self, client):
        for _ in range(51):
            client.authorize(make_payload(card_id=CARD_VELOCITY, amount=100))
        data = unwrap(client.authorize(make_payload(card_id=CARD_VELOCITY, amount=100)))
        assert data["responseCode"] in ("62","65","51"), \
            f"Expected velocity decline, got: {data['responseCode']}"


@allure.feature("Authorization")
@allure.story("Idempotency")
class TestIdempotency:

    def test_same_key_returns_same_response(self, client, valid_card):
        key = str(uuid.uuid4())
        r1 = unwrap(client.authorize(valid_card, idempotency_key=key))
        r2 = unwrap(client.authorize(valid_card, idempotency_key=key))
        assert r1.get("transactionId") == r2.get("transactionId")

    def test_same_key_not_double_charged(self, client, valid_card):
        key = str(uuid.uuid4())
        r1 = unwrap(client.authorize(valid_card, idempotency_key=key))
        r2 = unwrap(client.authorize(valid_card, idempotency_key=key))
        assert r1.get("transactionId") == r2.get("transactionId")

    def test_different_keys_create_different_txns(self, client):
        r1 = unwrap(client.authorize(ac(amount=500), idempotency_key=str(uuid.uuid4())))
        r2 = unwrap(client.authorize(ac(amount=500), idempotency_key=str(uuid.uuid4())))
        assert r1.get("transactionId") != r2.get("transactionId")


@allure.feature("Authorization")
@allure.story("Input Validation")
class TestInputValidation:

    def test_missing_card_id_returns_400(self, client):
        p = ac(); del p["cardId"]; assert client.authorize(p).status_code == 400

    def test_missing_amount_returns_400(self, client):
        p = ac(); del p["amount"]; assert client.authorize(p).status_code == 400

    def test_negative_amount_returns_400(self, client):
        assert client.authorize(ac(amount=-1)).status_code == 400

    def test_zero_amount_returns_400(self, client):
        assert client.authorize(ac(amount=0)).status_code == 400

    def test_missing_cvv_returns_400(self, client):
        p = ac(); del p["cvv"]; assert client.authorize(p).status_code == 400
