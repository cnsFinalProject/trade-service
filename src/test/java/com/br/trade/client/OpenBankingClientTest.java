package com.br.trade.client;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.br.trade.config.OpenBankingProperties;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class OpenBankingClientTest {

    private static final String BASE_URL = "http://openbanking.test";
    private static final String FAKE_KEY = "fake-test-key-0000";

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    @Test
    void 설정한_주소로_X_API_Key를_실어_보낸다() {
        OpenBankingClient client = new OpenBankingClient(builder, properties(BASE_URL, FAKE_KEY));
        server.expect(requestTo(BASE_URL + "/v2.0/bank/status"))
                .andExpect(header("X-API-Key", FAKE_KEY))
                .andRespond(withSuccess());

        client.restClient().get().uri("/v2.0/bank/status").retrieve().toBodilessEntity();

        server.verify();
    }

    @Test
    void 키가_비어_있으면_X_API_Key_헤더를_싣지_않는다() {
        OpenBankingClient client = new OpenBankingClient(builder, properties(BASE_URL, ""));
        server.expect(requestTo(BASE_URL + "/v2.0/bank/status"))
                .andExpect(headerDoesNotExist("X-API-Key"))
                .andRespond(withSuccess());

        client.restClient().get().uri("/v2.0/bank/status").retrieve().toBodilessEntity();

        server.verify();
    }

    private static OpenBankingProperties properties(String baseUrl, String apiKey) {
        return new OpenBankingProperties(null, baseUrl, apiKey, null);
    }
}
