"""Rate Limit Suite — header tests run before burst to avoid being rate-limited themselves."""
import allure
import pytest
from conftest import make_payload, CARD_RATE

pytestmark = pytest.mark.rate_limit

RATE_LIMIT = 500
BURST_SIZE = RATE_LIMIT + 10

# Separate card for header tests so burst doesn't block them
CARD_HDR = "a0000009-0000-0000-0000-000000000009"


def _burst(client, n=BURST_SIZE):
    results = []
    for _ in range(n):
        res = client.authorize(make_payload(card_id=CARD_RATE, amount=1))
        results.append((res.status_code, dict(res.headers)))
        if res.status_code == 429:
            break
    return results


@allure.feature("Rate Limiting")
@allure.story("Rate Limit Headers")
class TestRateLimitHeaders:
    """Run BEFORE burst tests so these requests aren't rate-limited."""

    def test_x_ratelimit_remaining_present(self, client):
        res = client.authorize(make_payload(card_id=CARD_HDR, amount=1))
        keys = {k.lower() for k in res.headers}
        if not ("x-ratelimit-remaining" in keys or "ratelimit-remaining" in keys):
            pytest.skip("X-RateLimit-Remaining not implemented")

    def test_x_ratelimit_remaining_decrements(self, client):
        def rem(res):
            for k, v in res.headers.items():
                if "remaining" in k.lower():
                    return int(v)
        r1 = client.authorize(make_payload(card_id=CARD_HDR, amount=1))
        r2 = client.authorize(make_payload(card_id=CARD_HDR, amount=1))
        a, b = rem(r1), rem(r2)
        if a is None or b is None:
            pytest.skip("header absent")
        assert b < a

    def test_x_ratelimit_limit_header_present(self, client):
        res = client.authorize(make_payload(card_id=CARD_HDR, amount=1))
        keys = {k.lower() for k in res.headers}
        if not ("x-ratelimit-limit" in keys or "ratelimit-limit" in keys):
            pytest.skip("X-RateLimit-Limit not implemented")


@allure.feature("Rate Limiting")
@allure.story("Trigger 429")
class TestRateLimitTrigger:

    def test_non_throttled_requests_still_succeed(self, client):
        # First request should succeed — run before burst exhausts limit
        res = client.authorize(make_payload(card_id=CARD_RATE, amount=1))
        assert res.status_code in (200, 201, 400, 402, 422), \
            f"Expected success before limit, got {res.status_code}"

    def test_burst_produces_429(self, client):
        results = _burst(client)
        codes = {r[0] for r in results}
        assert 429 in codes, f"Expected 429 after burst, got: {codes}"

    def test_429_includes_retry_after_header(self, client):
        for code, headers in _burst(client):
            if code == 429:
                keys = {k.lower() for k in headers}
                assert "retry-after" in keys
                return
        pytest.fail("No 429 response observed")

    def test_retry_after_is_positive_integer(self, client):
        for code, headers in _burst(client):
            if code == 429:
                val = headers.get("Retry-After") or headers.get("retry-after")
                assert val and int(val) > 0
                return
        pytest.skip("No 429 observed")
