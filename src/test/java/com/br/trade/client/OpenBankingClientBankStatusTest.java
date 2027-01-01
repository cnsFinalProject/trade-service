package com.br.trade.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.config.OpenBankingProperties;
import com.br.trade.dto.openbanking.BankStatusListResponse.Bank;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

/** INT-OB-05 참가은행 상태조회. 전체 기한 · 재시도 없음은 call()을 함께 쓰는 다른 테스트가 확인한다. */
@ExtendWith(OutputCaptureExtension.class)
class OpenBankingClientBankStatusTest {

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final OpenBankingClient client = new OpenBankingClient(builder,
            new OpenBankingProperties(null, "http://openbanking.test", "fake-test-key-0000", null, null));

    @Test
    void 쿼리_없이_불러_은행마다_열림과_점검을_읽는다() {
        // 주소 전체가 같아야 하므로 쿼리가 붙으면 실패한다
        server.expect(requestTo("http://openbanking.test/v2.0/bank/status"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("X-API-Key", "fake-test-key-0000"))
                .andRespond(json("""
                        {"api_tran_id":"fake","api_tran_dtm":"20270101120000000","rsp_code":"A0000","rsp_message":"",
                         "res_cnt":"2","res_list":[
                          {"bank_code_std":"901","bank_name":"가짜은행 A","bank_status":"Y"},
                          {"bank_code_std":"902","bank_name":"가짜은행 B","bank_status":"E"}]}"""));

        assertThat(client.getBankStatuses()).containsExactly(new Bank("901", "Y"), new Bank("902", "E"))
                .extracting(Bank::isOpen).containsExactly(true, false);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"D\"", "\"L\"", "\"F\"", "\"A\"", "\"y\"", "\"\"", "null"})
    void Y가_아니면_열림이_아니다(String bankStatus) {
        answer(json("{\"rsp_code\":\"A0000\",\"res_list\":[{\"bank_code_std\":\"901\",\"bank_status\":"
                + bankStatus + "}]}"));

        assertThat(client.getBankStatuses()).singleElement().returns(false, Bank::isOpen);
    }

    @Test
    void 거절이면_500이고_ERROR가_남는다(CapturedOutput output) {
        answer(json("{\"rsp_code\":\"A0999\",\"res_list\":null}"));

        assertFails(CommonErrorCode.INTERNAL_ERROR);
        assertThat(output.getAll()).containsPattern("ERROR .*INT-OB-05 rsp_code=A0999");
    }

    @Test
    void 응답이_없으면_503이다() {
        answer(withException(new IOException("연결 끊김")));

        assertFails(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    @Test
    void 본문이_없으면_503이다() {
        answer(withSuccess());

        assertFails(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 503})
    void 오픈뱅킹이_5xx면_503이다(int status) {
        answer(withStatus(HttpStatus.valueOf(status)));

        assertFails(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 404})
    void 오픈뱅킹이_4xx면_500이다(int status) {
        answer(withStatus(HttpStatus.valueOf(status)));

        assertFails(CommonErrorCode.INTERNAL_ERROR);
    }

    private void answer(ResponseCreator response) {
        server.expect(request -> { }).andRespond(response);
    }

    private void assertFails(CommonErrorCode expected) {
        assertThatThrownBy(client::getBankStatuses).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(expected));
    }

    private static ResponseCreator json(String body) {
        return withSuccess(body, MediaType.APPLICATION_JSON);
    }
}
