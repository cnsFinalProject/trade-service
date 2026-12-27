package com.br.trade.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.config.OpenBankingProperties;
import com.br.trade.dto.openbanking.UserInfoResponse;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

@ExtendWith(OutputCaptureExtension.class)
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

    @Test
    void 사용자_찾기는_이름을_본문에_실어_보내고_번호를_받는다() {
        OpenBankingClient client = new OpenBankingClient(builder, properties(BASE_URL, FAKE_KEY));
        server.expect(requestTo(BASE_URL + "/mock/users/lookup"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-API-Key", FAKE_KEY))
                .andExpect(content().json("{\"user_name\":\"가짜이름\"}"))
                .andRespond(json("{\"rsp_code\":\"A0000\",\"rsp_message\":\"\",\"user_seq_no\":\"1100000001\"}"));

        assertThat(client.findUserSeqNo("가짜이름")).contains("1100000001");
        server.verify();
    }

    @Test
    void 사용자_찾기가_거절되면_비어_있다() {
        assertThat(clientAnswering(json("{\"rsp_code\":\"A0999\",\"rsp_message\":\"없음\"}")).findUserSeqNo("가짜이름"))
                .isEmpty();
    }

    @Test
    void 등록_계좌_목록을_받는다() {
        OpenBankingClient client = new OpenBankingClient(builder, properties(BASE_URL, FAKE_KEY));
        server.expect(requestTo(BASE_URL + "/v2.0/user/me?user_seq_no=1100000001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(json("""
                        {"rsp_code":"A0000","user_name":"가짜이름","res_cnt":"1","res_list":[
                          {"fintech_use_num":"FAKE-FINTECH-NUM-1","bank_code_std":"901","bank_name":"가짜은행",
                           "account_num_masked":"901-***-***001","account_holder_name":"가짜이름","account_type":"P"}]}
                        """));

        assertThat(client.getAccounts("1100000001")).containsExactly(new UserInfoResponse.Account(
                "FAKE-FINTECH-NUM-1", "901", "가짜은행", "901-***-***001", "가짜이름"));
        server.verify();
    }

    @Test
    void 등록_계좌_조회가_거절되면_500이다() {
        assertFails(json("{\"rsp_code\":\"A0999\"}"), CommonErrorCode.INTERNAL_ERROR);
    }

    @Test
    void 정상_응답에_계좌_목록이_없으면_빈_목록이다() {
        assertThat(clientAnswering(json("{\"rsp_code\":\"A0000\"}")).getAccounts("1100000001")).isEmpty();
    }

    @Test
    void 응답이_없거나_5xx_3xx거나_읽을_수_없으면_503이고_사용자_번호를_로그에_남기지_않는다(CapturedOutput output) {
        assertFails(withException(new IOException("연결 끊김")), CommonErrorCode.UPSTREAM_UNAVAILABLE);
        assertFails(withStatus(HttpStatus.INTERNAL_SERVER_ERROR), CommonErrorCode.UPSTREAM_UNAVAILABLE);
        assertFails(withStatus(HttpStatus.FOUND).body("{\"rsp_code\":\"A0000\"}").contentType(MediaType.APPLICATION_JSON),
                CommonErrorCode.UPSTREAM_UNAVAILABLE);
        assertFails(json("{깨진 본문"), CommonErrorCode.UPSTREAM_UNAVAILABLE);
        assertFails(withSuccess(), CommonErrorCode.UPSTREAM_UNAVAILABLE);

        assertThat(output).contains("오픈뱅킹 호출 실패").doesNotContain("1100000001");
    }

    @Test
    void 오픈뱅킹_주소가_비어_있으면_503이다() {
        OpenBankingClient client = new OpenBankingClient(
                RestClient.builder().requestFactory(new HttpComponentsClientHttpRequestFactory()),
                properties("", FAKE_KEY));

        assertThatThrownBy(() -> client.getAccounts("1100000001"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE));
    }

    @Test
    void 키가_틀려_401이면_설정_잘못이라_500이다() {
        assertFails(withStatus(HttpStatus.UNAUTHORIZED), CommonErrorCode.INTERNAL_ERROR);
    }

    private static void assertFails(ResponseCreator response, CommonErrorCode expected) {
        assertThatThrownBy(() -> clientAnswering(response).getAccounts("1100000001"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(expected));
    }

    private static OpenBankingClient clientAnswering(ResponseCreator response) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer.bindTo(builder).build().expect(request -> { }).andRespond(response);
        return new OpenBankingClient(builder, properties(BASE_URL, FAKE_KEY));
    }

    private static ResponseCreator json(String body) {
        return withSuccess(body, MediaType.APPLICATION_JSON);
    }

    private static OpenBankingProperties properties(String baseUrl, String apiKey) {
        return new OpenBankingProperties(null, baseUrl, apiKey, null, null);
    }
}
