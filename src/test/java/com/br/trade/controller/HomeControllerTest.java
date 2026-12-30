package com.br.trade.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.event.OutboxRelay;
import com.br.trade.HomeTestData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** API-TR-01 · 02를 주소부터 DB까지 확인한다. 값의 규칙은 HomeQueryServiceTest가 본다. */
@SpringBootTest(properties = {"SERVICE_TOKEN=test-service-token", "spring.jpa.hibernate.ddl-auto=validate"})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class HomeControllerTest {

    private static final long ME = 1L;
    private static final long PEER = 2L;

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    MockMvc mockMvc;
    @Autowired
    JdbcClient jdbcClient;
    /** 가짜 이벤트가 로컬 Compose의 Kafka로 나가지 않게 막는다. */
    @MockitoBean
    OutboxRelay outboxRelay;

    private HomeTestData data;

    @BeforeEach
    void setUp() {
        data = new HomeTestData(jdbcClient);
        data.clear();
    }

    @AfterEach
    void 로그에_이름과_핀테크이용번호가_없다(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(HomeTestData.NAME, HomeTestData.FINTECH);
    }

    @Test
    void 금액_요약의_응답_칸이_명세와_똑같다() throws Exception {
        // 실행하는 날과 상관없이 값이 같게 연체가 없는 먼 날짜를 쓴다
        data.disburse(10, ME, PEER);
        long paid = data.installment(10, 1, 1, "1", "2020-01-31", 1000, "PAID");
        long next = data.installment(10, 1, 2, "2", "2999-01-31", 2000, "SCHEDULED");
        data.disburse(20, PEER, ME);
        long completed = data.installment(20, 1, 1, "1", "2020-01-31", 500, "PAID");

        String expected = """
                {"toReceive": 2000, "toRepay": 0, "contracts": [
                  {"contractId": 10, "myRole": "LENDER", "remaining": 2000, "nextDueDate": "2999-01-31",
                   "nextAmount": 2000, "overdue": false, "overdueDays": 0, "installments": [
                     {"installmentId": %d, "label": "1", "dueDate": "2020-01-31", "amount": 1000, "status": "PAID"},
                     {"installmentId": %d, "label": "2", "dueDate": "2999-01-31", "amount": 2000, "status": "SCHEDULED"}]}%s]}
                """;
        call("/summary").andExpect(status().isOk())
                .andExpect(content().json(expected.formatted(paid, next, ""), JsonCompareMode.STRICT));
        call("/summary", "includeCompleted", "true").andExpect(status().isOk())
                .andExpect(content().json(expected.formatted(paid, next, """
                        , {"contractId": 20, "myRole": "BORROWER", "remaining": 0, "nextDueDate": null,
                           "nextAmount": null, "overdue": false, "overdueDays": 0, "installments": [
                             {"installmentId": %d, "label": "1", "dueDate": "2020-01-31", "amount": 500, "status": "PAID"}]}
                        """.formatted(completed)), JsonCompareMode.STRICT));
    }

    @Test
    void 상환_일정의_응답_칸이_명세와_똑같다() throws Exception {
        data.disburse(10, ME, PEER);
        long overdue = data.installment(10, 1, 1, "1", "2020-01-31", 1000, "OVERDUE");
        long item = data.installment(10, 1, 2, "2", "2020-02-29", 2000, "SCHEDULED");

        call("/calendar", "month", "2020-02").andExpect(status().isOk()).andExpect(content().json("""
                {"receiveTotal": 2000, "repayTotal": 0, "days": [{"date": "2020-02-29", "items": [
                  {"contractId": 10, "installmentId": %d, "label": "2", "direction": "RECEIVE", "amount": 2000,
                   "status": "SCHEDULED", "peerName": "가짜이름2", "overdue": [
                     {"installmentId": %d, "label": "1", "dueDate": "2020-01-31", "amount": 1000}]}]}]}
                """.formatted(item, overdue), JsonCompareMode.STRICT));
    }

    @Test
    void 약속이_없으면_0과_빈_목록이다() throws Exception {
        call("/summary").andExpect(status().isOk()).andExpect(content().json("""
                {"toReceive": 0, "toRepay": 0, "contracts": []}
                """, JsonCompareMode.STRICT));
        call("/calendar", "month", "2027-01").andExpect(status().isOk()).andExpect(content().json("""
                {"receiveTotal": 0, "repayTotal": 0, "days": []}
                """, JsonCompareMode.STRICT));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "2027-1", "2027-13", "2027-00", "202701", "+12027-01", "2027-01-01"})
    void month의_형식이_다르면_400이다(String month) throws Exception {
        assertInvalid(call("/calendar", "month", month));
    }

    @Test
    void month가_없거나_includeCompleted의_형식이_다르면_400이다() throws Exception {
        assertInvalid(call("/calendar"));
        assertInvalid(call("/summary", "includeCompleted", "maybe"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/summary", "/calendar?month=2027-01"})
    void 회원_번호가_없으면_401이다(String path) throws Exception {
        mockMvc.perform(get("/api/v1/me" + path)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    private static void assertInvalid(ResultActions result) throws Exception {
        result.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    private ResultActions call(String path, String... param) throws Exception {
        var request = get("/api/v1/me" + path).header("X-User-Id", ME).header("X-User-Role", "USER");
        if (param.length == 2) {
            request.param(param[0], param[1]);
        }
        ResultActions result = mockMvc.perform(request);
        assertThat(result.andReturn().getResponse().getContentAsString()).doesNotContain(HomeTestData.FINTECH);
        return result;
    }
}
