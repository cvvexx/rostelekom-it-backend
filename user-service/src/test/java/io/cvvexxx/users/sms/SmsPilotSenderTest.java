package io.cvvexxx.users.sms;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class SmsPilotSenderTest {

    private final RestClient.Builder builder = RestClient.builder().baseUrl("https://smspilot.test");
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final SmsPilotSender sender = new SmsPilotSender(builder.build(), "test-key", "TEST");

    @Test
    void sendPostsOtpAndAcceptsQueuedMessage() {
        server.expect(requestTo("https://smspilot.test/api.php"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().formDataContains(Map.of("to", "79991234567", "send", "Код: 123456",
                        "apikey", "test-key", "format", "json", "from", "TEST")))
                .andRespond(withSuccess("""
                        {"send":[{"server_id":"42","phone":"79991234567","status":"0"}],"cost":"1.31"}
                        """, MediaType.APPLICATION_JSON));

        sender.send("+79991234567", "Код: 123456");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"error\":{\"code\":\"111\"}}",
            "{\"send\":[{\"server_id\":\"42\",\"status\":\"-2\",\"error\":\"212\"}]}",
            "{\"send\":[]}"
    })
    void sendRejectsFailedOrIncompleteResponse(String body) {
        server.expect(requestTo("https://smspilot.test/api.php"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> sender.send("+79991234567", "Код: 123456"))
                .isInstanceOf(SmsDeliveryException.class);
        server.verify();
    }
}
