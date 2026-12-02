package io.cvvexxx.users.sms;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.cvvexxx.users.phone.PhoneNumbersUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

@Slf4j
@Component
@ConditionalOnProperty(name = "app.sms.provider", havingValue = "smspilot")
public class SmsPilotSender implements SmsSender {

    private final RestClient client;
    private final String apiKey;
    private final String sender;

    @Autowired
    public SmsPilotSender(
            @Value("${SMSPILOT_API_KEY}") String apiKey,
            @Value("${SMSPILOT_SENDER:}") String sender
    ) {
        this(createClient(), apiKey, sender);
    }

    SmsPilotSender(RestClient client, String apiKey, String sender) {
        Assert.hasText(apiKey, "SMSPILOT_API_KEY is required");
        this.client = client;
        this.apiKey = apiKey;
        this.sender = sender;
    }

    private static RestClient createClient() {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(5));
        return RestClient.builder().baseUrl("https://smspilot.ru").requestFactory(factory).build();
    }

    @Override
    public void send(String phone, String message) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("to", phone.startsWith("+") ? phone.substring(1) : phone);
        form.add("send", message);
        form.add("apikey", apiKey);
        form.add("format", "json");
        if (StringUtils.hasText(sender)) {
            form.add("from", sender);
        }

        String maskedPhone = PhoneNumbersUtils.mask(phone);
        Response response;
        try {
            response = client
                    .post()
                    .uri("/api.php")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(Response.class);
        } catch (RestClientResponseException e) {
            log.warn("SMSPilot HTTP error for {}: status={}", maskedPhone, e.getStatusCode().value());
            throw new SmsDeliveryException();
        } catch (RestClientException e) {
            log.warn("SMSPilot request failed for {}: {}", maskedPhone, e.getClass().getSimpleName());
            throw new SmsDeliveryException();
        }

        // Шлюз может вернуть ошибку отправки даже с HTTP 200.
        if (response != null && response.error() != null) {
            log.warn("SMSPilot rejected SMS for {}: error={}", maskedPhone, response.error().code());
            throw new SmsDeliveryException();
        }
        if (response == null || response.send() == null || response.send().size() != 1
                || response.send().getFirst() == null) {
            log.warn("SMSPilot returned an incomplete response for {}", maskedPhone);
            throw new SmsDeliveryException();
        }
        var sms = response.send().getFirst();
        if (sms.serverId() == null || sms.serverId() <= 0 || sms.status() == null
                || sms.status() < 0 || sms.status() > 3) {
            log.warn("SMSPilot failed for {}: server_id={}, status={}, error={}",
                    maskedPhone, sms.serverId(), sms.status(), sms.error());
            throw new SmsDeliveryException();
        }
        log.info("SMSPilot accepted SMS for {}: server_id={}, status={}", maskedPhone, sms.serverId(), sms.status());
    }

    private record Response(List<Message> send, ApiError error) {
    }

    private record Message(@JsonProperty("server_id") Long serverId, Integer status, Integer error) {
    }

    private record ApiError(Integer code) {
    }
}
