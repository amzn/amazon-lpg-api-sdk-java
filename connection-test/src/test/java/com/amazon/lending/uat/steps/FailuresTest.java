/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static com.amazon.lending.uat.steps.LpgErrors.http;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.http.exception.LPGForbiddenException;
import com.amazon.lending.http.exception.LPGInvalidRequestException;
import com.amazon.lending.http.exception.LPGNonTransientServiceException;
import com.amazon.lending.http.exception.LPGRequestException;
import com.amazon.lending.http.exception.LPGTransientServiceException;
import com.amazon.lending.http.exception.LPGUnknownErrorException;
import com.amazon.lending.http.exception.impl.LPGExceptionConverter;
import com.google.api.client.http.GenericUrl;
import com.google.api.client.http.HttpHeaders;
import com.google.api.client.http.HttpRequest;
import com.google.api.client.http.HttpResponseException;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.services.sts.model.StsException;

import java.io.IOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.security.InvalidKeyException;
import java.security.SignatureException;
import java.time.Duration;
import java.util.List;

class FailuresTest {

    @Test
    void anLpgErrorKeepsItsStatusAndErrorFieldsOnly() {
        String body = "{\"illegalArguments\":[\"loanDataReportingFrequency\"],"
                + "\"message\":\"Illegal argument(s) from the client\",\"echo\":\"FAKE-PAYLOAD\"}";

        String text = Failures.describe(new LPGInvalidRequestException("400 Bad Request", http(400, body)));

        assertEquals("LPGInvalidRequestException status=400 illegalArguments=[\"loanDataReportingFrequency\"] "
                + "message=Illegal argument(s) from the client", text);
        assertFalse(text.contains("FAKE-PAYLOAD"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"{not json", "[]", "<Error/>"})
    void anLpgErrorWithoutErrorFieldsIsItsStatus(String body) {
        assertEquals("LPGForbiddenException status=403",
                Failures.describe(new LPGForbiddenException("403 Forbidden\n{\"message\":\"x\"}", http(403, body))));
    }

    @Test
    void theErrorFieldsComeFromTheBody() {
        assertEquals("message=x", Failures.lpgError("{\"message\":\"x\"}"));
    }

    @Test
    void otherExceptionsAreClassOnly() {
        assertEquals("IOException", Failures.describe(new IOException("body with payload")));
    }

    @Test
    void theRequestIdComesFromTheHttpError() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("x-amzn-RequestId", "a1b2c3d4-0000-1111-2222-3333aaaa5555");
        headers.set("x-amz-apigw-id", "Zx9_abc=");

        assertEquals("LPGNonTransientServiceException status=500 requestId=a1b2c3d4-0000-1111-2222-3333aaaa5555"
                + " message=Internal server error", Failures.describe(new LPGNonTransientServiceException(
                "500 Internal Server Error", http(500, headers, "{\"message\":\"Internal server error\"}"))));
    }

    @Test
    void theGatewayIdStandsInForAMissingRequestId() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("x-amz-apigw-id", "Zx9_abc=");

        assertEquals("LPGNonTransientServiceException status=500 apigwId=Zx9_abc=",
                Failures.describe(new LPGNonTransientServiceException("500", http(500, headers))));
    }

    @Test
    void aRequestIdThatIsNotOneIsLeftOut() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("x-amzn-RequestId", "not a request id; <script>");

        assertEquals("LPGNonTransientServiceException status=500",
                Failures.describe(new LPGNonTransientServiceException("500", http(500, headers))));
    }

    @Test
    void theStatusIsTheOneLpgAnswered() {
        LPGInvalidRequestException notFound = new LPGInvalidRequestException("404 Not Found",
                http(404, "{\"message\":\"x\"}"));

        assertEquals("LPGInvalidRequestException status=404 message=x", Failures.describe(notFound));
        assertTrue(Failures.lpgSays(notFound, 404, "x"));
        assertFalse(Failures.lpgSays(notFound, 400, "x"));
    }

    @Test
    void anLpgErrorTheSdkRaisedItselfHasNoStatus() {
        LPGInvalidRequestException local = new LPGInvalidRequestException("400 {\"message\":\"x\"}",
                new InvalidKeyException("key material"));
        LPGNonTransientServiceException mapping = new LPGNonTransientServiceException("Unrecognized category");

        assertEquals("LPGInvalidRequestException (cause InvalidKeyException)", Failures.describe(local));
        assertEquals("LPGNonTransientServiceException", Failures.describe(mapping));
        assertFalse(Failures.lpgSays(local, 400, "x"));
        assertFalse(Failures.lpgSays(mapping, 500, "unrecognized"));
    }

    @Test
    void otherExceptionsNameTheirRootCauseClass() {
        assertEquals("IOException (cause SignatureException)", Failures.describe(
                new IOException("body", new IllegalStateException("x", new SignatureException("y")))));
    }

    @Test
    void anAwsErrorGivesItsStatusCodeAndRequestId() {
        assertEquals("StsException status=403 code=InvalidClientTokenId requestId=a1b2-c3", Failures.describe(
                StsException.builder().statusCode(403).message("details").requestId("a1b2-c3")
                        .awsErrorDetails(AwsErrorDetails.builder().errorCode("InvalidClientTokenId").build()).build()));
        assertEquals("StsException status=403", Failures.describe(StsException.builder().statusCode(403)
                .requestId("not one; <x>").build()));
        assertEquals("StsException status=400", Failures.describe(StsException.builder().statusCode(400)
                .awsErrorDetails(AwsErrorDetails.builder().errorMessage("no code").build()).build()));
        assertEquals("StsException status=500", Failures.describe(StsException.builder().statusCode(500).build()));
    }

    @Test
    void anAwsErrorCodeThatIsNotOneIsLeftOut() {
        assertEquals("StsException status=403", Failures.describe(StsException.builder().statusCode(403)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("Denied for FAKE-PAYLOAD").build()).build()));
        assertEquals("StsException status=403 code=" + "C".repeat(64), Failures.describe(StsException.builder()
                .statusCode(403).awsErrorDetails(AwsErrorDetails.builder().errorCode("C".repeat(64)).build()).build()));
        assertEquals("StsException status=403", Failures.describe(StsException.builder().statusCode(403)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("C".repeat(65)).build()).build()));
    }

    @Test
    void aCyclicCauseChainEnds() {
        IllegalStateException first = new IllegalStateException("a");
        IllegalArgumentException second = new IllegalArgumentException("b", first);
        first.initCause(second);

        assertEquals("IllegalStateException (cause IllegalArgumentException)", Failures.describe(first));
    }

    @Test
    void describeIsCapped() {
        String longBody = "{\"message\":\"" + "x".repeat(1000) + "\"}";

        String described = Failures.describe(new LPGInvalidRequestException("400", http(400, longBody)));

        assertEquals(300, described.length());
        assertTrue(described.startsWith("LPGInvalidRequestException status=400 message=xxx"));
    }

    @Test
    void onlyTextErrorFieldsAreKept() {
        assertEquals("illegalArguments=[\"a\",\"b\"]", Failures.lpgError("{\"message\":{\"echo\":\"FAKE-PAYLOAD\"},"
                + "\"illegalArguments\":[\"a\",\"b\"]}"));
        assertEquals("", Failures.lpgError("{\"illegalArguments\":[{\"v\":\"FAKE-PAYLOAD\"}],\"message\":7}"));
        assertEquals("", Failures.lpgError("{\"message\":null}"));
    }

    @Test
    void lpgSaysMatchesTheFullErrorFieldsEvenPastTheShortenedDescription() {
        String body = "{\"illegalArguments\":[\"" + "x".repeat(400) + "\"],\"message\":\"Resource"
                + " APPLICATION has expired\"}";
        LPGForbiddenException e = new LPGForbiddenException("403 Forbidden", http(403, body));

        assertFalse(Failures.describe(e).contains("has expired"));
        assertTrue(Failures.lpgSays(e, 403, "resource application HAS EXPIRED"));
        assertFalse(Failures.lpgSays(e, 400, "has expired"));
        assertFalse(Failures.lpgSays(e, 403, "cannot find resource"));
        assertFalse(Failures.lpgSays(new LPGForbiddenException(null, http(403)), 403, "x"));
    }

    @Test
    void errorFieldNamesMatchInAnyCase() {
        LPGForbiddenException e = new LPGForbiddenException("403 Forbidden", http(403, "{\"Message\":\"User is not"
                + " authorized to access this resource with an explicit deny\"}"));

        assertEquals("LPGForbiddenException status=403 message=User is not authorized to access this resource with an"
                + " explicit deny", Failures.describe(e));
        assertTrue(Failures.lpgSays(e, 403, "explicit deny"));
    }

    @Test
    void onlyAFieldsFirstLineIsKept() {
        String body = "{\"message\":\"The request signature we calculated does not match.\\n\\nThe Canonical String"
                + " for this request should have been\\n'POST\\nx-api-key:FAKE-API-KEY\\n'\","
                + "\"illegalArguments\":[\"a\\nFAKE-VALUE\",\"b\\u0007\"]}";

        assertEquals("illegalArguments=[\"a\",\"b\"] message=The request signature we calculated does not match.",
                Failures.lpgError(body));
    }

    @Test
    void unicodeLineBreaksEndTheLineAndControlCharactersGo() {
        assertEquals("message=a [31mb", Failures.lpgError("{\"message\":\"a\\u009b[31m\\u202eb\\u0085FAKE-VALUE\"}"));
        assertEquals("message=c", Failures.lpgError("{\"message\":\"c\\u2028FAKE-VALUE\"}"));
    }

    @Test
    void resourceTokensAreMasked() {
        String token = token("0123456789abcdef0123");

        assertEquals("message=Cannot find resource for token <token>",
                Failures.lpgError("{\"message\":\"Cannot find resource for token " + token + "\"}"));
    }

    @Test
    void anErrorTheSdkConvertedFromAnAnswerIsDescribed() throws Exception {
        MockLowLevelHttpResponse answer = new MockLowLevelHttpResponse().setStatusCode(404)
                .setContent("{\"message\":\"Not found\",\"echo\":\"FAKE-PAYLOAD\"}")
                .addHeader("x-amzn-RequestId", "a1b2c3d4");
        HttpRequest request = new MockHttpTransport.Builder().setLowLevelHttpResponse(answer).build()
                .createRequestFactory().buildGetRequest(new GenericUrl("https://example.com/offers/x"));
        HttpResponseException http = assertThrows(HttpResponseException.class, request::execute);

        LPGRequestException e = new LPGExceptionConverter().convertException(http, List.of());

        assertInstanceOf(LPGInvalidRequestException.class, e, "the SDK maps 404 to an invalid request");
        assertEquals("LPGInvalidRequestException status=404 requestId=a1b2c3d4 message=Not found",
                Failures.describe(e));
        assertTrue(Failures.lpgSays(e, 404, "not found"));
    }

    @Test
    void lpgSaysLooksAtTheErrorFieldsOnly() {
        LPGRequestException e = new LPGInvalidRequestException("400 Bad Request\nGET https://example.com/offers/x\n"
                + "{\"message\":\"m\"}", http(400, "{\"message\":\"m\",\"echo\":\"FAKE-PAYLOAD\"}"));

        assertTrue(Failures.lpgSays(e, 400, "m"));
        assertFalse(Failures.lpgSays(e, 400, "offers/x"));
        assertFalse(Failures.lpgSays(e, 400, "FAKE-PAYLOAD"));
        assertFalse(Failures.lpgSays(e, 400, "message"), "a field's name is not its text");
    }

    @Test
    void customerIdsNextToPunctuationAreMasked() {
        assertEquals("message=<customer id>_x account.<customer id> A1B2C3D4E5F6G7H8I",
                Failures.lpgError("{\"message\":\"A1B2C3D4E5F6G7_x account.AFAKEID0000001 A1B2C3D4E5F6G7H8I\"}"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "Customer\\tA1B2C3D4E5F6G7 x|message=Customer <customer id> x",
        "Customer\\u200bA1B2C3D4E5F6G7 x|message=Customer<customer id> x",
        "Customer A1B2C3\\u200bD4E5F6G7 x|message=Customer <customer id> x",
        "Customer A1B2C3D4E5F6\\u200bG7H x|message=Customer <customer id> x",
        "Customer A1B2C3D4E5F6G7\\tx|message=Customer <customer id> x",
        "token\\tamzn1.lending.offer.us.0123456789abcdef0123|message=token <token>",
        "token amzn1.lending.offer.us.0\\u200b123456789abcdef0123|message=token <token>",
        "token amzn1.lending.offer.us.0\\t123456789abcdef0123|message=token <token>",
        "token amzn1.lend\\u200bing.offer\\t.us.0123456789abcdef0123 x|message=token <token> x",
        "a\\tb\\u200bc\\u0007\\u200b|message=a bc",
        "c A1B2C3\\ufe0fD4E5F6G7 x|message=c <customer id> x",
        "token amzn1.lend\\u3164ing.offer.us.0123456789\\u034fabcdef0123|message=token <token>"})
    void invisibleCharactersNeverHideAnIdOrToken(String text, String expected) {
        assertEquals(expected, Failures.lpgError("{\"message\":\"" + text + "\"}"));
    }

    @Test
    void anArrayEntryIsMaskedTheSameWay() {
        assertEquals("illegalArguments=[\"Customer <customer id> x\"]",
                Failures.lpgError("{\"illegalArguments\":[\"Customer\\tA1B2C3D4E5F6G7 x\"]}"));
    }

    @Test
    void aLongLineIsMaskedQuickly() {
        String token = token("a".repeat(100_000));
        String ids = "A\\u200b".repeat(20_000);

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            assertEquals("message=<token>", Failures.lpgError("{\"message\":\"" + token + "\"}"));
            assertDoesNotThrow(() -> Failures.describe(new LPGInvalidRequestException("400", http(400,
                    "{\"message\":\"A" + "B".repeat(100_000) + " " + ids + "\"}"))));
        });
    }

    @Test
    void lpgSaysReadsTheTextWithoutItsInvisibleCharacters() {
        LPGRequestException e = new LPGInvalidRequestException("400",
                http(400, "{\"message\":\"Cannot\\tfind\\u200b resource\"}"));

        assertTrue(Failures.lpgSays(e, 400, "cannot find resource"));
    }

    @Test
    void lpgSaysMatchesEachArrayEntryOnItsOwn() {
        LPGRequestException e = new LPGInvalidRequestException("400",
                http(400, "{\"illegalArguments\":[\"say \\\"hi\\\"\",\"b\"]}"));

        assertTrue(Failures.lpgSays(e, 400, "say \"hi\""));
        assertFalse(Failures.lpgSays(e, 400, "\",\"b"));
    }

    @Test
    void theCapKeepsSurrogatePairsWhole() {
        String prefix = "LPGInvalidRequestException status=400 message=";
        String text = "x".repeat(299 - prefix.length()) + "\uD83D\uDE00tail";

        String described = Failures.describe(new LPGInvalidRequestException("400",
                http(400, "{\"message\":\"" + text + "\"}")));

        assertEquals(299, described.length());
        assertFalse(Character.isHighSurrogate(described.charAt(described.length() - 1)));
    }

    @Test
    void anEmptyArrayIsNotAnErrorText() {
        assertEquals("message=m", Failures.lpgError("{\"illegalArguments\":[],\"message\":\"m\"}"));
    }

    @Test
    void customerIdsInLpgMessagesAreMasked() {
        String described = Failures.describe(new LPGInvalidRequestException("400 Bad Request", http(400, "{\"message\":"
                + "\"Customer A1B2C3D4E5F6G7 or AFAKECUSTOMERID has existing active loans; see ACCOUNT_LOCK\"}")));

        assertEquals("LPGInvalidRequestException status=400 message=Customer <customer id> or <customer id> has"
                + " existing active loans; see ACCOUNT_LOCK", described);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "A1BCDEFGHIJK|<customer id>",
        "A1BCDEFGHIJKLMNO|<customer id>",
        "A1BCDEFGHIJ|A1BCDEFGHIJ",
        "A1BCDEFGHIJKLMNOP|A1BCDEFGHIJKLMNOP"})
    void aCustomerIdIsTwelveToSixteenCharacters(String id, String shown) {
        assertEquals("message=x " + shown + " y", Failures.lpgError("{\"message\":\"x " + id + " y\"}"));
    }

    @ParameterizedTest
    @ValueSource(ints = {0x034F, 0x115F, 0x1160, 0x17B4, 0x17B5, 0x180B, 0x180F, 0x3164, 0xFE00, 0xFE0F, 0xFFA0,
        0xE0100, 0xE01EF})
    void everyListedInvisibleCharacterIsGlue(int codePoint) {
        String id = "A1B2C3" + Character.toString(codePoint) + "D4E5F6G7";

        assertEquals("message=x <customer id> y", Failures.lpgError(
                Support.mapper().createObjectNode().put("message", "x " + id + " y").toString()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc123-def456_xyz", "a.b-c_D", "-x_"})
    void aTokenIsMaskedWholeWhateverItsIdHolds(String id) {
        assertEquals("message=No token <token>.", Failures.lpgError("{\"message\":\"No token " + token(id) + ".\"}"));
        assertEquals("message=<token>", Failures.lpgError("{\"message\":\"amzn1.lending.loan-2." + id + "\"}"));
    }

    @Test
    void anStsRefusalWhileSigningIsNamedAsStss() throws Exception {
        MockLowLevelHttpResponse answer = new MockLowLevelHttpResponse().setStatusCode(403)
                .setContent("<ErrorResponse><Error><Code>AccessDenied</Code></Error></ErrorResponse>")
                .addHeader("x-amzn-RequestId", "sts-request-1");
        HttpRequest request = new MockHttpTransport.Builder().setLowLevelHttpResponse(answer).build()
                .createRequestFactory().buildGetRequest(new GenericUrl("https://sts.amazonaws.com?Action=AssumeRole"));
        HttpResponseException http = assertThrows(HttpResponseException.class, request::execute);

        LPGRequestException e = new LPGExceptionConverter().convertException(http, List.of());

        assertEquals("LPGForbiddenException from STS status=403 requestId=sts-request-1", Failures.describe(e));
        HttpResponseException jsonBody = new HttpResponseException.Builder(403, "", new HttpHeaders())
                .setMessage("403 Forbidden\nPOST https://sts.amazonaws.com?Action=AssumeRole")
                .setContent("{\"message\":\"x\"}").build();
        assertFalse(Failures.lpgSays(new LPGForbiddenException("403", jsonBody), 403, "x"));
        HttpResponseException lpgQuotingSts = new HttpResponseException.Builder(400, "", new HttpHeaders())
                .setMessage("400 Bad Request\nGET https://example.com/offers/x\n\nPOST https://sts.amazonaws.com/")
                .setContent("{\"message\":\"x\"}").build();
        assertEquals("LPGInvalidRequestException status=400 message=x", Failures.describe(
                new LPGInvalidRequestException("400", lpgQuotingSts)), "only line two is the request");
    }

    @Test
    void lpgAnsweredReadsTheHttpStatus() {
        LPGInvalidRequestException notFound = new LPGInvalidRequestException("404", http(404));

        assertTrue(Failures.lpgAnswered(notFound, 404));
        assertFalse(Failures.lpgAnswered(notFound, 400));
        assertFalse(Failures.lpgAnswered(new LPGInvalidRequestException("400"), 400));
        HttpResponseException sts = new HttpResponseException.Builder(403, "", new HttpHeaders())
                .setMessage("403 Forbidden\nPOST https://sts.amazonaws.com?Action=AssumeRole").build();
        assertFalse(Failures.lpgAnswered(new LPGForbiddenException("403", sts), 403));
    }

    /** A fake offer token in LPG's id form. */
    private static String token(String id) {
        return "amzn1.lending.offer.us." + id;
    }

    @Test
    void anAnswerIsLostOnTimeoutsResetsAndLpgServerErrors() {
        assertTrue(Failures.answerLost(new IOException("wrapped", new SocketException("Connection reset"))));
        assertTrue(Failures.answerLost(new SocketException("Socket closed")));
        assertFalse(Failures.isTimeout(new SocketException("Connection reset")));
        assertTrue(Failures.answerLost(new SocketTimeoutException("Read timed out")));
        assertTrue(Failures.answerLost(new IOException("wrapped", new SocketTimeoutException("x"))));
        assertTrue(Failures.answerLost(new LPGNonTransientServiceException("500", http(500))));
        assertTrue(Failures.answerLost(new LPGTransientServiceException("502")));
        assertFalse(Failures.answerLost(new LPGInvalidRequestException("400", http(400))));
        assertFalse(Failures.answerLost(new LPGForbiddenException("403")));
        assertFalse(Failures.answerLost(new IOException("connection reset")));
        assertFalse(Failures.answerLost(new LPGUnknownErrorException("409 Conflict", http(409))));
        assertTrue(Failures.answerLost(new LPGUnknownErrorException("504 Gateway Timeout", http(504))));
    }

    @Test
    void isTimeoutLooksThroughCausesAndEndsOnACycle() {
        assertTrue(Failures.isTimeout(new SocketTimeoutException()));
        assertTrue(Failures.isTimeout(new IllegalStateException(new IOException(new SocketTimeoutException()))));
        assertFalse(Failures.isTimeout(new IOException("no timeout")));
        Exception first = new Exception("first");
        Exception second = new Exception("second", first);
        first.initCause(second);
        assertFalse(assertTimeoutPreemptively(Duration.ofSeconds(5), () -> Failures.isTimeout(first)));
    }
}
