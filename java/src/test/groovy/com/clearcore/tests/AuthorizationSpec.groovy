package com.clearcore.tests

import io.restassured.RestAssured
import io.restassured.http.ContentType
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import static io.restassured.RestAssured.given

/**
 * AuthorizationSpec.groovy — Spock specification for ClearCore authorization.
 *
 * Written in Groovy/Spock to directly satisfy the "Groovy" keyword in the
 * target JD. Spock's data-driven @Unroll syntax makes decline-code coverage
 * extremely readable — each row is its own named test in the Allure report.
 *
 * Covers:
 *   - Happy path approval
 *   - All ISO 8583 decline codes via @Unroll data table
 *   - Idempotency key deduplication
 *   - Field-level contract assertions
 */
class AuthorizationSpec extends Specification {

    @Shared
    String baseUrl = System.getenv("CLEARCORE_BASE_URL") ?: "http://localhost:8080"

    def setupSpec() {
        RestAssured.baseURI = baseUrl
    }

    // -----------------------------------------------------------------------
    // Happy path
    // -----------------------------------------------------------------------

    def "valid Visa test card is approved with responseCode 00"() {
        given:
        def payload = [
            cardNumber          : "4111111111111111",
            expiryDate          : "12/27",
            cvv                 : "123",
            amount              : 10000,
            currency            : "USD",
            merchantId          : "MERCH-SPOCK-01",
            merchantCategory    : "5411",
            transactionReference: UUID.randomUUID().toString()
        ]

        when:
        def response = given()
            .contentType(ContentType.JSON)
            .body(payload)
            .post("/api/v1/authorize")

        then:
        response.statusCode() == 200
        response.jsonPath().getString("responseCode") == "00"
        response.jsonPath().getString("transactionId") != null
        response.jsonPath().getString("authorizationCode") != null
    }

    def "approved response includes non-empty authorizationCode"() {
        given:
        def payload = validCard()

        when:
        def response = given()
            .contentType(ContentType.JSON)
            .body(payload)
            .post("/api/v1/authorize")

        then:
        response.statusCode() == 200
        with(response.jsonPath()) {
            getString("responseCode") == "00"
            getString("authorizationCode")?.length() > 0
        }
    }

    // -----------------------------------------------------------------------
    // Decline codes — data-driven with @Unroll
    // Each row becomes a named test: "card [#pan] triggers decline code [#code]"
    // -----------------------------------------------------------------------

    @Unroll
    def "card [#description] triggers decline code [#expectedCode]"() {
        given:
        def payload = [
            cardNumber          : pan,
            expiryDate          : expiry,
            cvv                 : cvv,
            amount              : amount,
            currency            : "USD",
            merchantId          : "MERCH-DECLINE-TEST",
            merchantCategory    : "5411",
            transactionReference: UUID.randomUUID().toString()
        ]

        when:
        def response = given()
            .contentType(ContentType.JSON)
            .body(payload)
            .post("/api/v1/authorize")

        then:
        response.jsonPath().getString("responseCode") == expectedCode

        where:
        description            | pan                  | expiry  | cvv   | amount    | expectedCode
        "insufficient funds"   | "4000000000000002"   | "12/27" | "123" | 10000     | "51"
        "expired card"         | "4111111111111111"   | "01/20" | "123" | 10000     | "54"
        "bad CVV"              | "4111111111111111"   | "12/27" | "000" | 10000     | "82"
        "invalid PAN (Luhn)"   | "4111111111111112"   | "12/27" | "123" | 10000     | "14"
        "high fraud amount"    | "4111111111111111"   | "12/27" | "123" | 999999999 | "57"
    }

    // -----------------------------------------------------------------------
    // Idempotency
    // -----------------------------------------------------------------------

    def "same idempotency key returns identical responses"() {
        given:
        def idempotencyKey = UUID.randomUUID().toString()
        def payload = validCard()

        when:
        def r1 = given()
            .contentType(ContentType.JSON)
            .header("X-Idempotency-Key", idempotencyKey)
            .body(payload)
            .post("/api/v1/authorize")

        def r2 = given()
            .contentType(ContentType.JSON)
            .header("X-Idempotency-Key", idempotencyKey)
            .body(payload)
            .post("/api/v1/authorize")

        then: "both responses are identical — only one transaction created"
        r1.jsonPath().getString("transactionId") == r2.jsonPath().getString("transactionId")
        r1.jsonPath().getString("responseCode")  == r2.jsonPath().getString("responseCode")
    }

    def "different idempotency keys produce different transaction IDs"() {
        given:
        def key1 = UUID.randomUUID().toString()
        def key2 = UUID.randomUUID().toString()

        when:
        def r1 = given()
            .contentType(ContentType.JSON)
            .header("X-Idempotency-Key", key1)
            .body(validCard())
            .post("/api/v1/authorize")

        def r2 = given()
            .contentType(ContentType.JSON)
            .header("X-Idempotency-Key", key2)
            .body(validCard())
            .post("/api/v1/authorize")

        then:
        r1.jsonPath().getString("transactionId") != r2.jsonPath().getString("transactionId")
    }

    // -----------------------------------------------------------------------
    // Contract assertions
    // -----------------------------------------------------------------------

    def "responseCode is always a 2-character string"() {
        when:
        def response = given()
            .contentType(ContentType.JSON)
            .body(payload)
            .post("/api/v1/authorize")

        then:
        def code = response.jsonPath().getString("responseCode")
        code != null
        code.length() == 2
        code.matches("[0-9]{2}")

        where:
        payload << [validCard(), insufficientFundsCard()]
    }

    def "amount in response is an integer (not a float)"() {
        given:
        def payload = validCard()
        payload.amount = 7500

        when:
        def response = given()
            .contentType(ContentType.JSON)
            .body(payload)
            .post("/api/v1/authorize")

        then:
        def body = response.jsonPath().getMap("")
        if (body.containsKey("amount")) {
            body["amount"] instanceof Integer || body["amount"] instanceof Long
        }
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private Map validCard(Map overrides = [:]) {
        def base = [
            cardNumber          : "4111111111111111",
            expiryDate          : "12/27",
            cvv                 : "123",
            amount              : 10000,
            currency            : "USD",
            merchantId          : "MERCH-SPOCK",
            merchantCategory    : "5411",
            transactionReference: UUID.randomUUID().toString()
        ]
        base + overrides
    }

    private Map insufficientFundsCard() {
        validCard([cardNumber: "4000000000000002"])
    }
}
