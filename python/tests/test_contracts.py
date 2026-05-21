"""Contracts Suite — uses CARD_CONTRACTS."""
import allure, pytest
from jsonschema import validate
from conftest import make_payload, unwrap, CARD_CONTRACTS, APPROVAL_STATUS

pytestmark = pytest.mark.contracts

def cc(**ov):
    b = make_payload(card_id=CARD_CONTRACTS); b.update(ov); return b


@allure.feature("Contracts")
@allure.story("Authorization Response Schema")
class TestAuthorizationContract:

    def test_approval_response_schema(self, client, authorize_schema):
        validate(instance=unwrap(client.authorize(cc())), schema=authorize_schema)

    def test_decline_response_schema(self, client, authorize_schema, insufficient_funds_card):
        validate(instance=unwrap(client.authorize(insufficient_funds_card)), schema=authorize_schema)

    def test_response_code_is_string(self, client):
        assert isinstance(unwrap(client.authorize(cc()))["responseCode"], str)

    def test_response_code_is_two_chars(self, client):
        assert len(unwrap(client.authorize(cc()))["responseCode"]) == 2

    def test_response_wrapped_in_api_response(self, client):
        body = client.authorize(cc()).json()
        assert body.get("success") is True

    def test_transaction_id_present_on_approval(self, client):
        res = client.authorize(cc())
        assert res.status_code == APPROVAL_STATUS
        data = unwrap(res)
        assert data.get("responseCode") == "00"
        assert data.get("transactionId") is not None


@allure.feature("Contracts")
@allure.story("Transaction Resource Schema")
class TestTransactionResourceContract:

    def _auth(self, client):
        res = client.authorize(cc(amount=500))
        assert res.status_code == APPROVAL_STATUS
        data = unwrap(res)
        assert data.get("responseCode") == "00"
        return str(data["transactionId"])

    def test_get_transaction_schema(self, client, transaction_schema):
        txn_id = self._auth(client)
        res = client.get_transaction(txn_id)
        assert res.status_code == 200
        validate(instance=unwrap(res), schema=transaction_schema)

    def test_transaction_status_is_valid_enum(self, client):
        valid = {"AUTHORIZED","CAPTURED","SETTLED","REVERSED","REFUNDED",
                 "PARTIALLY_REFUNDED","DECLINED","FAILED","VOIDED","CANCELLED"}
        data = unwrap(client.get_transaction(self._auth(client)))
        assert data["status"] in valid

    def test_unknown_transaction_returns_404(self, client):
        assert client.get_transaction("00000000-0000-0000-0000-000000000000").status_code == 404

    def test_error_response_has_success_false(self, client):
        body = client.get_transaction("00000000-0000-0000-0000-000000000000").json()
        assert body.get("success") is False
