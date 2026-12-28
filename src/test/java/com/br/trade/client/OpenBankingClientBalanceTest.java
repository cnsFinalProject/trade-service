package com.br.trade.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.config.OpenBankingProperties;
import com.br.trade.dto.openbanking.AccountBalanceResponse;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

/** INT-OB-07 잔액조회. 전체 기한 · 재시도 없음은 call()을 함께 쓰는 다른 테스트가 확인한다. */
@ExtendWith(OutputCaptureExtension.class)
class OpenBankingClientBalanceTest {

    private static final String BANK_TRAN_ID = "M202612345U000000001";
    private static final String FINTECH_USE_NUM = "120202699999999999999901";
    private static final String AVAILABLE = "7654321";

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final OpenBankingClient client = new OpenBankingClient(builder,
            new OpenBankingProperties(null, "http://openbanking.test", "fake-test-key-0000", null, null));

    @AfterEach
    void 로그에_핀테크이용번호와_잔액이_없다(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(FINTECH_USE_NUM, AVAILABLE);
    }

    @Test
    void 명세의_쿼리로_불러_출금_가능_금액을_받는다() {
        server.expect(requestTo(Matchers.startsWith("http://openbanking.test/v2.0/account/balance/fin_num?")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("X-API-Key", "fake-test-key-0000"))
                .andExpect(queryParam("bank_tran_id", BANK_TRAN_ID))
                .andExpect(queryParam("fintech_use_num", FINTECH_USE_NUM))
                .andExpect(queryParam("tran_dtime", matchesPattern("\\d{14}")))
                .andExpect(request -> assertThat(Duration.between(
                        LocalDateTime.parse(request.getURI().getQuery().replaceAll(".*tran_dtime=", ""),
                                DateTimeFormatter.ofPattern("yyyyMMddHHmmss")),
                        LocalDateTime.now(ZoneId.of("Asia/Seoul"))).abs()).isLessThan(Duration.ofMinutes(1)))
                .andRespond(json(balance("A0000", "000", AVAILABLE)));

        assertThat(client.getAvailableAmount(BANK_TRAN_ID, FINTECH_USE_NUM)).hasValue(7_654_321L);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"\"", "null"})
    void 은행_점검이면_비어_있다(String bankRspCode) {
        answer(json("{\"rsp_code\":\"A0002\",\"bank_rsp_code\":" + bankRspCode + ",\"available_amt\":\"\"}"));

        assertThat(client.getAvailableAmount(BANK_TRAN_ID, FINTECH_USE_NUM)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"A0999,''", "A0002,404", "A0000,404", "A0000,''"})
    void 그_밖의_거절이면_500이고_ERROR가_남는다(String rspCode, String bankRspCode, CapturedOutput output) {
        answer(json(balance(rspCode, bankRspCode, "")));

        assertFails(CommonErrorCode.INTERNAL_ERROR);
        assertThat(output.getAll()).containsPattern("ERROR .*INT-OB-07 .*rsp_code=" + rspCode);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"\"", "null", "\"7654321원\""})
    void 출금_가능_금액을_읽을_수_없으면_503이다(String availableAmt) {
        answer(json("{\"rsp_code\":\"A0000\",\"bank_rsp_code\":\"000\",\"available_amt\":" + availableAmt + "}"));

        assertFails(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    @Test
    void 응답이_없으면_503이다() {
        answer(withException(new IOException("연결 끊김")));

        assertFails(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    @Test
    void 은행이_답하지_않아_오픈뱅킹이_503이면_503이다() {
        answer(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertFails(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    @Test
    void 응답의_toString에_잔액이_없다() {
        assertThat(new AccountBalanceResponse("A0000", "000", AVAILABLE).toString()).doesNotContain(AVAILABLE);
    }

    private void answer(ResponseCreator response) {
        server.expect(request -> { }).andRespond(response);
    }

    private void assertFails(CommonErrorCode expected) {
        assertThatThrownBy(() -> client.getAvailableAmount(BANK_TRAN_ID, FINTECH_USE_NUM))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(expected);
                    assertThat(e).hasNoCause();
                    assertThat(e.getMessage()).doesNotContain(FINTECH_USE_NUM, AVAILABLE);
                });
    }

    private static ResponseCreator json(String body) {
        return withSuccess(body, MediaType.APPLICATION_JSON);
    }

    private static String balance(String rspCode, String bankRspCode, String availableAmt) {
        return """
                {"api_tran_id":"fake","rsp_code":"%s","rsp_message":"","bank_rsp_code":"%s","fintech_use_num":"%s",
                 "balance_amt":"9999999","available_amt":"%s","account_type":"1","product_name":"가짜은행 입출금"}
                """.formatted(rspCode, bankRspCode, FINTECH_USE_NUM, availableAmt);
    }
}
