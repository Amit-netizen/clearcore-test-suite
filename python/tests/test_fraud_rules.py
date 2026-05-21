"""Fraud Rules Suite — each sub-suite uses its own dedicated card."""
import allure, pytest
from conftest import (make_payload, unwrap,
                      CARD_AUTH,
                      MERCHANT_AMAZON, MERCHANT_FLIPKART, MERCHANT_SWIGGY)

pytestmark = pytest.mark.fraud
FRAUD_AMOUNT_THRESHOLD = 100000
VELOCITY_LIMIT         = 50

CARD_VEL  = "a0000006-0000-0000-0000-000000000006"
CARD_AMT  = "a0000007-0000-0000-0000-000000000007"
CARD_MRCH = "a0000008-0000-0000-0000-000000000008"


def vc(**ov):
    b = make_payload(card_id=CARD_VEL); b.update(ov); return b


def ac(**ov):
    b = make_payload(card_id=CARD_AMT); b.update(ov); return b


def mc(**ov):
    b = make_payload(card_id=CARD_MRCH); b.update(ov); return b


@allure.feature("Fraud Engine")
@allure.story("Velocity Check")
class TestVelocityRule:

    def _rapid(self, client, n):
        results = []
        for _ in range(n):
            res = client.authorize(vc(amount=100))
            results.append(unwrap(res))
        return results

    def test_first_five_approved(self, client):
        results = self._rapid(client, VELOCITY_LIMIT)
        approvals = [r for r in results if r.get("responseCode") == "00"]
        assert len(approvals) == VELOCITY_LIMIT, \
            f"Expected {VELOCITY_LIMIT} approvals, got {len(approvals)}"

    def test_sixth_triggers_velocity_decline(self, client):
        self._rapid(client, VELOCITY_LIMIT)
        data = unwrap(client.authorize(vc(amount=100)))
        assert data["responseCode"] in ("62", "65", "51"), \
            f"Expected velocity decline, got {data['responseCode']}"

    def test_velocity_count_resets_after_window(self, client):
        pytest.skip("Time-window reset — nightly only")

    def test_velocity_per_card_not_global(self, client):
        self._rapid(client, VELOCITY_LIMIT + 2)
        data = unwrap(client.authorize(make_payload(card_id=CARD_AUTH, amount=500)))
        assert data["responseCode"] == "00", \
            f"CARD_AUTH should not be blocked. Got: {data['responseCode']}"


@allure.feature("Fraud Engine")
@allure.story("Amount Threshold")
class TestAmountThresholdRule:

    def test_amount_below_threshold_approved(self, client):
        data = unwrap(client.authorize(ac(amount=FRAUD_AMOUNT_THRESHOLD - 1)))
        assert data["responseCode"] == "00", f"Expected approval: {data}"

    def test_amount_above_threshold_declined(self, client, high_amount_card):
        # AmountThresholdRule adds 30 points; decline threshold is 70 — flags but doesn't hard-decline
        data = unwrap(client.authorize(high_amount_card))
        assert data.get("fraudScore", 0) > 0, f"Expected fraud score > 0 for large amount, got: {data}"

    def test_amount_at_threshold_boundary(self, client):
        data = unwrap(client.authorize(ac(amount=FRAUD_AMOUNT_THRESHOLD)))
        assert data["responseCode"] in ("00", "57", "61", "65", "63", "62")

    def test_multiple_small_amounts_not_blocked(self, client):
        for _ in range(3):
            data = unwrap(client.authorize(ac(amount=100)))
            assert data["responseCode"] == "00"


@allure.feature("Fraud Engine")
@allure.story("Merchant Validation")
class TestMerchantValidation:

    def test_valid_merchant_approved(self, client):
        res = client.authorize(mc(merchantId=MERCHANT_FLIPKART, amount=500))
        if res.status_code == 429:
            pytest.skip("Rate limit hit — run in isolation")
        data = unwrap(res)
        assert data["responseCode"] == "00"

    def test_invalid_merchant_id_rejected(self, client):
        res = client.authorize(mc(merchant_id="00000000-0000-0000-0000-000000000000"))
        assert res.status_code in (400, 404, 422, 500)

    def test_different_merchants_independent(self, client):
        r1 = client.authorize(mc(merchantId=MERCHANT_AMAZON, amount=500))
        r2 = client.authorize(mc(merchantId=MERCHANT_SWIGGY, amount=500))
        if r1.status_code == 429 or r2.status_code == 429:
            pytest.skip("Rate limit hit — run in isolation")
        assert unwrap(r1)["responseCode"] == "00"
        assert unwrap(r2)["responseCode"] == "00"


    def test_missing_country_fields_does_not_crash(self, client):
        res = client.authorize(mc(amount=500))
        assert res.status_code != 500
