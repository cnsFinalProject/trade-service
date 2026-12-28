package com.br.trade.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.trade.client.OpenBankingClient;
import com.br.trade.client.UserClient;
import com.br.trade.dto.openbanking.AccountTransactionListResponse;
import com.br.trade.dto.user.TransferAccountResponse;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepType;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferStepRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** 상환 도우미(ai)가 부르는 거래내역 · 상환 전망 API를 실제 MariaDB와 함께 확인한다. */
@SpringBootTest(properties = {
        "SERVICE_TOKEN=test-service-token",
        "spring.jpa.hibernate.ddl-auto=validate"
})
@AutoConfigureMockMvc
@Testcontainers
class AssistantInternalControllerTest {

    private static final long USER_ID = 2L;
    private static final long OTHER_USER_ID = 9L;
    private static final String FINTECH_USE_NUM = "120202699999999999999901";
    private static final String BAROBARO_TRAN_ID = "M202612345U000000001";

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private TransferRepository transferRepository;

    @Autowired
    private TransferStepRepository stepRepository;

    @Autowired
    private InstallmentRepository installmentRepository;

    @MockitoBean
    private UserClient userClient;

    @MockitoBean
    private OpenBankingClient openBankingClient;

    private final LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));

    @BeforeEach
    void setUp() {
        stepRepository.deleteAllInBatch();
        transferRepository.deleteAllInBatch();
        installmentRepository.deleteAllInBatch();
        when(userClient.getTransferAccount(USER_ID))
                .thenReturn(new TransferAccountResponse(FINTECH_USE_NUM, "901", "가짜이름"));
        when(openBankingClient.getAvailableAmount(any(), eq(FINTECH_USE_NUM))).thenReturn(OptionalLong.of(300000));
    }

    @Test
    void 우리_송금_기록에_있는_번호만_바로바로_거래로_표시한다() throws Exception {
        long transferId = disburse(10L, USER_ID, TransferStatus.SUCCEEDED);
        stepRepository.save(TransferStep.builder()
                .transferId(transferId).type(TransferStepType.DEPOSIT).seq(1).bankTranId(BAROBARO_TRAN_ID)
                .fintechUseNum(FINTECH_USE_NUM).amount(100000).requestedAt(Instant.now()).build());
        givenPage(null, "Y", "77",
                item(28, "입금", 100000, BAROBARO_TRAN_ID),
                item(25, "입금", 2500000, "M202699999U000000002"),
                item(20, "출금", 45000, "M202699999U000000003"));

        requestTransactions("2026-12-01", "2026-12-28", null)
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"items": [
                           {"date": "2026-12-28", "amount": 100000, "direction": "IN", "isBarobaro": true},
                           {"date": "2026-12-25", "amount": 2500000, "direction": "IN", "isBarobaro": false},
                           {"date": "2026-12-20", "amount": 45000, "direction": "OUT", "isBarobaro": false}
                         ],
                         "nextCursor": "77"}
                        """, JsonCompareMode.STRICT));
    }

    @Test
    void 마지막_쪽이면_다음_쪽_값이_null이다() throws Exception {
        givenPage("77", "N", "");

        requestTransactions("2026-12-01", "2026-12-28", "77")
                .andExpect(status().isOk())
                .andExpect(content().json("{\"items\": [], \"nextCursor\": null}", JsonCompareMode.STRICT));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/transactions?from=20261201&to=2026-12-28",
            "/transactions?from=2026-12-01",
            "/transactions?from=2026-12-01&to=2026-12-28&cursor=abc",
            "/repayment-outlook",
            "/repayment-outlook?days=-1",
            "/repayment-outlook?days=366"
    })
    void 잘못된_값은_400과_code로_답한다(String path) throws Exception {
        mockMvc.perform(get("/internal/users/2" + path).header("X-Service-Token", "test-service-token"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").isNotEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/transactions?from=2026-12-01&to=2026-12-28", "/repayment-outlook?days=7"})
    void 서비스_토큰이_없으면_401이다(String path) throws Exception {
        mockMvc.perform(get("/internal/users/2" + path))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void 빌린_계약마다_가장_이른_안_갚은_회차와_잔액을_준다() throws Exception {
        disburse(10L, USER_ID, TransferStatus.SUCCEEDED);
        insertInstallment(10L, 1, 1, today.minusDays(40), 10000, "PAID");
        insertInstallment(10L, 1, 2, today.minusDays(3), 20000, "OVERDUE");
        insertInstallment(10L, 1, 3, today.plusDays(5), 30000, "SCHEDULED");
        disburse(11L, USER_ID, TransferStatus.SUCCEEDED);
        insertInstallment(11L, 1, 1, today.plusDays(1), 99000, "SUPERSEDED");
        insertInstallment(11L, 2, 1, today.plusDays(7), 40000, "SCHEDULED");
        // 아래는 모두 빠져야 한다: 기간 밖, 남이 빌린 계약, 대여가 끝나지 않은 계약
        disburse(12L, USER_ID, TransferStatus.SUCCEEDED);
        insertInstallment(12L, 1, 1, today.plusDays(8), 50000, "SCHEDULED");
        disburse(13L, OTHER_USER_ID, TransferStatus.SUCCEEDED);
        insertInstallment(13L, 1, 1, today.plusDays(1), 60000, "SCHEDULED");
        disburse(14L, USER_ID, TransferStatus.UNKNOWN);
        insertInstallment(14L, 1, 1, today.plusDays(1), 70000, "SCHEDULED");

        requestOutlook()
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"items": [
                           {"contractId": 10, "nextDue": "%s", "amount": 20000, "overdueDays": 3},
                           {"contractId": 11, "nextDue": "%s", "amount": 40000, "overdueDays": 0}
                         ],
                         "balance": 300000}
                        """.formatted(today.minusDays(3), today.plusDays(7)), JsonCompareMode.STRICT));
    }

    @Test
    void 잔액을_모르면_0원으로_답하지_않고_503이다() throws Exception {
        when(openBankingClient.getAvailableAmount(any(), any())).thenReturn(OptionalLong.empty());

        requestOutlook()
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));
    }

    private ResultActions requestTransactions(
            String from, String to, String cursor) throws Exception {
        var request = get("/internal/users/{userId}/transactions", USER_ID)
                .header("X-Service-Token", "test-service-token").param("from", from).param("to", to);
        return mockMvc.perform(cursor == null ? request : request.param("cursor", cursor));
    }

    private ResultActions requestOutlook() throws Exception {
        return mockMvc.perform(get("/internal/users/{userId}/repayment-outlook", USER_ID)
                .header("X-Service-Token", "test-service-token").param("days", "7"));
    }

    private void givenPage(String cursor, String nextPageYn, String next, AccountTransactionListResponse.Item... items) {
        when(openBankingClient.getTransactions(any(), eq(FINTECH_USE_NUM), eq(LocalDate.of(2026, 12, 1)),
                eq(LocalDate.of(2026, 12, 28)), eq(cursor)))
                .thenReturn(new AccountTransactionListResponse("A0000", "000", nextPageYn, next, List.of(items)));
    }

    private static AccountTransactionListResponse.Item item(int day, String inout, long amount, String bankTranId) {
        return new AccountTransactionListResponse.Item(LocalDate.of(2026, 12, day), inout, amount, bankTranId);
    }

    private long disburse(long contractId, long receiverId, TransferStatus status) {
        long id = transferRepository.save(Transfer.builder()
                .requestNo("T-" + contractId).idemKey("00000000-0000-0000-0000-0000000000" + contractId)
                .contractId(contractId).contractNo("L-TEST").kind(TransferKind.DISBURSE)
                .senderId(1L).receiverId(receiverId).senderName("가짜보냄").receiverName("가짜받음")
                .senderFintechUseNum("120202699999999999999902").receiverFintechUseNum(FINTECH_USE_NUM)
                .amount(100000).schedule("[{}]").requestedAt(Instant.now()).build()).getId();
        Integer changed = transactionTemplate.execute(tx -> transferRepository.changeStatus(
                id, List.of(TransferStatus.REQUESTED), status, "SVC:trade-service"));
        assertThat(changed).isEqualTo(1);
        return id;
    }

    private void insertInstallment(long contractId, int version, int no, LocalDate dueDate, long principal,
                                   String status) {
        jdbcClient.sql("""
                insert into tb_rpmt_inst_d (ctrt_sn, ctrt_ver_no, doc_no, inst_no, inst_indct_nm, dudt_ymd,
                                            prn_clm_amt, int_clm_amt, pay_prn_amt, stts_cd)
                values (?, ?, 'L-TEST', ?, ?, ?, ?, 0, ?, ?)
                """)
                .params(contractId, version, no, String.valueOf(no), dueDate, principal,
                        "PAID".equals(status) ? principal : 0, status)
                .update();
    }
}
