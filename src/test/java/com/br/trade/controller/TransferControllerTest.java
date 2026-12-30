package com.br.trade.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.event.OutboxRelay;
import com.br.trade.HomeTestData;
import com.br.trade.client.ContractClient;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.client.UserClient;
import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStepStatus;
import com.br.trade.entity.TransferStepType;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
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

/** 송금 조회를 주소부터 DB까지 확인한다. 값의 규칙은 TransferQueryServiceTest가 본다. */
@SpringBootTest(properties = {"SERVICE_TOKEN=test-service-token", "spring.jpa.hibernate.ddl-auto=validate"})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class TransferControllerTest {

    private static final long LENDER = 1L;
    private static final long BORROWER = 2L;
    private static final long STRANGER = 3L;
    private static final long CONTRACT = 10L;

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    MockMvc mockMvc;
    @Autowired
    JdbcClient jdbcClient;
    @MockitoBean
    ContractClient contractClient;
    @MockitoBean
    UserClient userClient;
    @MockitoBean
    OpenBankingClient openBankingClient;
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
    void 다른_서비스와_은행을_부르지_않고_로그에_이름과_핀테크이용번호가_없다(CapturedOutput output) {
        verifyNoInteractions(contractClient, userClient, openBankingClient);
        assertThat(output.getAll()).doesNotContain(HomeTestData.NAME, HomeTestData.FINTECH);
    }

    @Test
    void 송금_상태의_응답_칸이_명세와_똑같고_요청번호로_불러도_본문이_같다() throws Exception {
        long installment = data.installment(CONTRACT, 1, 1, "1", "2027-01-31", 1000, "SCHEDULED");
        long id = data.repay(CONTRACT, installment, BORROWER, LENDER, 1000, TransferStatus.FAILED);
        data.failureCode(id, TransferFailureCode.DEPOSIT_REJECTED_RETURNED);
        data.step(id, TransferStepType.WITHDRAW, TransferStepStatus.SUCCEEDED,
                Instant.parse("2026-12-01T03:00:00.500Z"));
        String requestNo = JsonPath.read(body(call("/transfers/" + id, BORROWER)), "$.transferNo");
        String expected = """
                {"transferId": %d, "transferNo": "%s", "kind": "REPAY", "contractId": 10, "installmentId": %d,
                 "amount": 1000, "status": "FAILED", "failureCode": %s, "failureMessage": %s, "nextAction": "%s",
                 "requestedAt": "2026-12-01T03:00:00Z", "withdrawnAt": "2026-12-01T03:00:00.500Z", "depositedAt": null}
                """;

        call("/transfers/" + id, BORROWER).andExpect(status().isOk()).andExpect(content().json(
                expected.formatted(id, requestNo, installment, "\"DEPOSIT_REJECTED_RETURNED\"",
                        "\"상대 주계좌에 들어가지 않아 내 주계좌로 돌려드렸어요.\"", "RETRY"), JsonCompareMode.STRICT));
        call("/transfers/" + id, LENDER).andExpect(status().isOk()).andExpect(content().json(
                expected.formatted(id, requestNo, installment, null, null, "NONE"), JsonCompareMode.STRICT));
        for (long userId : new long[] {BORROWER, LENDER}) {
            assertThat(body(call("/transfer-requests/" + requestNo, userId)))
                    .isEqualTo(body(call("/transfers/" + id, userId)));
        }
    }

    @Test
    void 대여_송금은_회차_칸이_null이다() throws Exception {
        long id = data.disburse(CONTRACT, LENDER, BORROWER);

        assertThat(body(call("/transfers/" + id, LENDER))).contains("\"installmentId\":null");
    }

    @ParameterizedTest
    @NullSource
    @EnumSource(TransferFailureCode.class)
    void 받는_사람의_본문에는_실패_코드와_문장이_글자로도_없다(TransferFailureCode code) throws Exception {
        long id = data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.FAILED);
        data.failureCode(id, code);
        String message = JsonPath.read(body(call("/transfers/" + id, LENDER)), "$.failureMessage");

        String received = body(call("/transfers/" + id, BORROWER));

        assertThat(message).isNotBlank();
        assertThat(received).contains("\"failureCode\":null", "\"failureMessage\":null").doesNotContain(message);
        if (code != null) {
            assertThat(received).doesNotContain(code.name());
        }
    }

    @Test
    void 반환_보류는_두_사람에게_확인_중으로만_보인다() throws Exception {
        long id = data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.RETURN_HELD);

        for (long userId : new long[] {LENDER, BORROWER}) {
            assertThat(body(call("/transfers/" + id, userId)))
                    .contains("\"status\":\"CONFIRMING\"", "\"nextAction\":\"WAIT\"").doesNotContain("RETURN_HELD");
        }
    }

    @Test
    void 없는_송금은_404이고_경고_로그를_남기지_않는다(CapturedOutput output) throws Exception {
        for (String path : new String[] {"/transfers/999999", "/transfer-requests/T-NONE"}) {
            call(path, LENDER).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("TRANSFER_NOT_FOUND"));
        }

        assertThat(output.getAll().lines().filter(line -> line.contains("TRANSFER_NOT_FOUND")))
                .noneMatch(line -> line.contains(" WARN ") || line.contains(" ERROR "));
    }

    @Test
    void 남의_송금은_403이고_번호가_숫자가_아니면_400이다() throws Exception {
        long id = data.disburse(CONTRACT, LENDER, BORROWER);
        String requestNo = JsonPath.read(body(call("/transfers/" + id, LENDER)), "$.transferNo");

        for (String path : new String[] {"/transfers/" + id, "/transfer-requests/" + requestNo}) {
            call(path, STRANGER).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_PARTY"));
        }
        call("/transfers/abc", LENDER).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void 송금_내역의_응답_칸이_명세와_똑같다() throws Exception {
        long returned = data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.FAILED);
        data.failureCode(returned, TransferFailureCode.DEPOSIT_REJECTED_RETURNED);
        data.step(returned, TransferStepType.WITHDRAW, TransferStepStatus.SUCCEEDED,
                Instant.parse("2026-12-01T03:00:00.500Z"));
        long succeeded = data.disburse(CONTRACT, LENDER, BORROWER);
        String returnedNo = JsonPath.read(body(call("/transfers/" + returned, LENDER)), "$.transferNo");
        String succeededNo = JsonPath.read(body(call("/transfers/" + succeeded, LENDER)), "$.transferNo");

        call("/contracts/10/transfers", LENDER).andExpect(status().isOk()).andExpect(content().json("""
                {"items": [
                  {"transferId": %d, "transferNo": "%s", "kind": "DISBURSE", "amount": 100000, "status": "FAILED",
                   "requestedAt": "2026-12-01T03:00:00Z", "withdrawnAt": "2026-12-01T03:00:00.500Z",
                   "depositedAt": null, "fromLabel": "내 주계좌", "toLabel": "가짜이름2님 주계좌", "returned": true},
                  {"transferId": %d, "transferNo": "%s", "kind": "DISBURSE", "amount": 100000, "status": "COMPLETED",
                   "requestedAt": "2026-12-01T03:00:00Z", "withdrawnAt": null,
                   "depositedAt": "2026-12-01T03:00:01Z", "fromLabel": "내 주계좌", "toLabel": "가짜이름2님 주계좌",
                   "returned": false}]}
                """.formatted(returned, returnedNo, succeeded, succeededNo), JsonCompareMode.STRICT));
    }

    @Test
    void 송금_내역은_기록이_없으면_빈_목록이고_남의_것은_403이고_숫자가_아니면_400이다() throws Exception {
        call("/contracts/10/transfers", STRANGER).andExpect(status().isOk())
                .andExpect(content().json("{\"items\": []}", JsonCompareMode.STRICT));
        data.disburse(CONTRACT, LENDER, BORROWER);
        call("/contracts/10/transfers", STRANGER).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_PARTY"));
        call("/contracts/abc/transfers", LENDER).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/transfers/1", "/transfer-requests/T-NONE", "/contracts/10/transfers"})
    void 회원_번호가_없으면_401이다(String path) throws Exception {
        mockMvc.perform(get("/api/v1" + path)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    private ResultActions call(String path, long userId) throws Exception {
        ResultActions result = mockMvc.perform(get("/api/v1" + path)
                .header("X-User-Id", userId).header("X-User-Role", "USER"));
        assertThat(body(result)).doesNotContain(HomeTestData.FINTECH);
        return result;
    }

    private static String body(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }
}
