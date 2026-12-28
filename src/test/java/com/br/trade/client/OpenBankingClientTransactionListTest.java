package com.br.trade.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.config.OpenBankingProperties;
import com.br.trade.dto.openbanking.AccountTransactionListResponse;
import java.time.LocalDate;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** 거래내역조회 호출이 약속한 파라미터로 나가고, 답을 코드에 맞게 옮기는지 확인한다. */
@ExtendWith(OutputCaptureExtension.class)
class OpenBankingClientTransactionListTest {

    private static final String BANK_TRAN_ID = "M202612345U000000001";
    private static final String FINTECH_USE_NUM = "120202699999999999999901";
    private static final LocalDate FROM = LocalDate.of(2026, 12, 1);
    private static final LocalDate TO = LocalDate.of(2026, 12, 28);

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final OpenBankingClient client = new OpenBankingClient(builder,
            new OpenBankingProperties(null, "http://openbanking.test", "fake-test-key-0000", null, null));

    @Test
    void 첫_쪽은_다음_쪽_값을_비워_보내고_줄을_읽는다() {
        expectCall(null, """
                {"rsp_code": "A0000", "bank_rsp_code": "000", "next_page_yn": "Y",
                 "befor_inquiry_trace_info": "77",
                 "res_list": [
                   {"tran_date": "20261225", "tran_time": "090000", "inout_type": "입금", "print_content": "급여",
                    "tran_amt": "2500000", "after_balance_amt": "2600000", "bank_tran_id": "M202612345U000000009"}
                 ]}
                """);

        AccountTransactionListResponse page = client.getTransactions(BANK_TRAN_ID, FINTECH_USE_NUM, FROM, TO, null);

        assertThat(page.nextPageYn()).isEqualTo("Y");
        assertThat(page.beforInquiryTraceInfo()).isEqualTo("77");
        assertThat(page.resList()).containsExactly(new AccountTransactionListResponse.Item(
                LocalDate.of(2026, 12, 25), "입금", 2500000, "M202612345U000000009"));
        assertThat(page.toString()).doesNotContain("2500000");
        assertThat(page.resList().getFirst().toString()).doesNotContain("2500000");
        server.verify();
    }

    @Test
    void 다음_쪽은_받은_값을_그대로_보낸다() {
        expectCall("77", """
                {"rsp_code": "A0000", "bank_rsp_code": "000", "next_page_yn": "N",
                 "befor_inquiry_trace_info": "", "res_list": []}
                """);

        assertThat(client.getTransactions(BANK_TRAN_ID, FINTECH_USE_NUM, FROM, TO, "77").resList()).isEmpty();
        server.verify();
    }

    @Test
    void 은행_점검이면_잠시_뒤_다시_할_수_있는_오류다() {
        expectCall(null, """
                {"rsp_code": "A0002", "bank_rsp_code": "", "next_page_yn": "N",
                 "befor_inquiry_trace_info": "", "res_list": []}
                """);

        assertFails(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    @Test
    void 거절이면_다시_해도_같은_오류다(CapturedOutput output) {
        expectCall(null, """
                {"rsp_code": "A0999", "bank_rsp_code": "", "next_page_yn": "N",
                 "befor_inquiry_trace_info": "", "res_list": []}
                """);

        assertFails(CommonErrorCode.INTERNAL_ERROR);
        assertThat(output).contains("A0999").doesNotContain(FINTECH_USE_NUM);
    }

    @Test
    void 금액을_읽을_수_없으면_빈_목록으로_넘기지_않는다() {
        expectCall(null, """
                {"rsp_code": "A0000", "bank_rsp_code": "000", "next_page_yn": "N",
                 "befor_inquiry_trace_info": "",
                 "res_list": [{"tran_date": "20261225", "inout_type": "입금", "tran_amt": "이백만",
                               "bank_tran_id": "M202612345U000000009"}]}
                """);

        assertFails(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    private void expectCall(String cursor, String body) {
        server.expect(requestTo(Matchers.startsWith(
                        "http://openbanking.test/v2.0/account/transaction_list/fin_num?")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("X-API-Key", "fake-test-key-0000"))
                .andExpect(queryParam("bank_tran_id", BANK_TRAN_ID))
                .andExpect(queryParam("fintech_use_num", FINTECH_USE_NUM))
                .andExpect(queryParam("inquiry_type", "A"))
                .andExpect(queryParam("inquiry_base", "D"))
                .andExpect(queryParam("from_date", "20261201"))
                .andExpect(queryParam("to_date", "20261228"))
                .andExpect(queryParam("sort_order", "D"))
                .andExpect(queryParam("tran_dtime", matchesPattern("\\d{14}")))
                .andExpect(cursor == null
                        ? request -> assertThat(request.getURI().getQuery()).doesNotContain("befor_inquiry_trace_info")
                        : queryParam("befor_inquiry_trace_info", cursor))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }

    private void assertFails(CommonErrorCode expected) {
        assertThatThrownBy(() -> client.getTransactions(BANK_TRAN_ID, FINTECH_USE_NUM, FROM, TO, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(expected));
    }
}
