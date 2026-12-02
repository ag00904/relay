package io.github.ag00904.relay.delivery;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SignaturesTest {

    private static final String SECRET = "whsec_test_secret_value";
    private static final String BODY = "{\"orderId\":42}";

    @Test
    void signatureVerifiesWithSameSecretAndBody() {
        String header = Signatures.sign(SECRET, 1_700_000_000L, BODY);
        assertThat(header).startsWith("t=1700000000,v1=");
        assertThat(Signatures.verify(SECRET, header, BODY)).isTrue();
    }

    @Test
    void rejectsTamperedBodyWrongSecretAndGarbage() {
        String header = Signatures.sign(SECRET, 1_700_000_000L, BODY);
        assertThat(Signatures.verify(SECRET, header, "{\"orderId\":43}")).isFalse();
        assertThat(Signatures.verify("another_secret_value", header, BODY)).isFalse();
        assertThat(Signatures.verify(SECRET, "v1=abc", BODY)).isFalse();
        assertThat(Signatures.verify(SECRET, "t=notanumber,v1=abc", BODY)).isFalse();
    }
}
