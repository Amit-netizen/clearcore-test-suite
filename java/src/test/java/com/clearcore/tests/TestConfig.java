package com.clearcore.tests;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.restassured.RestAssured;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.BeforeAll;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import static io.restassured.RestAssured.given;

public abstract class TestConfig {
    protected static final String BASE_URL =
            System.getenv().getOrDefault("CLEARCORE_BASE_URL", "http://clearcore:8080");
    protected static final ObjectMapper MAPPER = new ObjectMapper();

    protected static final String VALID_CARD_ID  = "d4e5f6a7-b8c9-0123-defa-234567890123";
    protected static final String VALID_MERCHANT = "a1b2c3d4-e5f6-7890-abcd-ef1234567890";
    protected static final String VALID_CVV      = "123";
    protected static final int    DEFAULT_AMOUNT = 10_000;

    @BeforeAll
    static void configureRestAssured() {
        RestAssured.baseURI = BASE_URL;
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();
    }

    protected static Map<String, Object> validCardPayload() {
        return validCardPayload(DEFAULT_AMOUNT);
    }

    protected static Map<String, Object> validCardPayload(int amount) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("cardId",     VALID_CARD_ID);
        payload.put("merchantId", VALID_MERCHANT);
        payload.put("cvv",        VALID_CVV);
        payload.put("amount",     amount);
        payload.put("currency",   "INR");
        return payload;
    }

    protected static RequestSpecification jsonRequest() {
        return given()
                .baseUri(BASE_URL)
                .contentType("application/json")
                .accept("application/json");
    }

    protected static String authorizeAndGetId() {
        return authorizeAndGetId(DEFAULT_AMOUNT);
    }

    protected static String authorizeAndGetId(int amount) {
        var response = jsonRequest()
                .body(validCardPayload(amount))
                .post("/api/v1/transactions/authorize");
        response.then().statusCode(201);
        String code = response.jsonPath().getString("data.responseCode");
        if (!"00".equals(code)) {
            throw new IllegalStateException("Authorization failed with code: " + code);
        }
        return response.jsonPath().getString("data.transactionId");
    }
}