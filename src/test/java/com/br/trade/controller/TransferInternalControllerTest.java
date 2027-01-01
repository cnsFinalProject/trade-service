package com.br.trade.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.client.UserClient;
import com.br.trade.dto.openbanking.BankStatusListResponse.Bank;
import com.br.trade.dto.user.TransferAccountResponse;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepStatus;
import com.br.trade.entity.TransferStepType;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferStepRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** INT-TR-07을 주소부터 DB까지 확인한다. user · 오픈뱅킹의 HTTP 모양은 각 Client 테스트가 본다. */
@SpringBootTest(properties = "SERVICE_TOKEN=test-service-token")
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class TransferInternalControllerTest {

    private static final long USER_ID = 7L;
    private static final long LIMIT = 10_000_000L;
    private static final long PLENTY = 87_654_321L;
    private static final String NAME = "가짜이름";
    private static final String FINTECH_USE_NUM = "120202699999999999999901";
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TransferRepository transferRepository;
    @Autowired
    TransferStepRepository stepRepository;
    @Autowired
    TransactionTemplate transactionTemplate;
    @Autowired
    JdbcClient jdbcClient;
    @MockitoBean
    UserClient userClient;
    @MockitoBean
    OpenBankingClient openBankingClient;

    private int serial;

    @BeforeEach
    void setUp() {
        stepRepository.deleteAllInBatch();
        transferRepository.deleteAllInBatch();
        jdbcClient.sql("delete from tb_rpmt_inst_d").update();
        when(userClient.getTransferAccount(USER_ID)).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return new TransferAccountResponse(FINTECH_USE_NUM, "901", NAME);
        });
        banks("Y", "Y");
        available(PLENTY);
    }

    @AfterEach
    void 로그에_이름과_핀테크이용번호와_잔액이_없다(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(NAME, FINTECH_USE_NUM, String.valueOf(PLENTY));
    }

    @Test
    void 한도와_잔액이_넉넉하면_통과하고_아무것도_저장하지_않는다() throws Exception {
        precheck(1000).andExpect(status().isOk())
                .andExpect(content().json("{\"ok\": true, \"reason\": null}", JsonCompareMode.STRICT));

        // 거래번호 20자와 user가 준 핀테크이용번호로 묻는다
        verify(openBankingClient).getAvailableAmount(argThat(id -> id.matches("M202612345U\\d{9}")), eq(FINTECH_USE_NUM));
        assertThat(transferRepository.count()).isZero();
        assertThat(stepRepository.count()).isZero();
    }

    @ParameterizedTest
    @CsvSource({"1000,true,", "999,false,INSUFFICIENT_BALANCE"})
    void 출금_가능_금액이_보낼_금액보다_작을_때만_막는다(long available, boolean ok, String reason) throws Exception {
        available(available);

        assertAnswer(precheck(1000), ok, reason);
    }

    @Test
    void 보내는_사람_은행이_점검이면_잔액조회를_부르지_않고_BANK_MAINTENANCE다(CapturedOutput output) throws Exception {
        banks("E", "Y");

        assertAnswer(precheck(1000), false, "BANK_MAINTENANCE");
        verify(openBankingClient).getBankStatuses();
        verify(openBankingClient, never()).getAvailableAmount(any(), any());
        assertThat(output).containsOnlyOnce("userId=7 reason=BANK_MAINTENANCE");
    }

    @Test
    void 다른_은행만_점검이면_통과한다() throws Exception {
        banks("Y", "E");

        assertAnswer(precheck(1000), true, null);
    }

    @Test
    void 은행_상태를_받지_못하면_통과가_아니라_503이다() throws Exception {
        when(openBankingClient.getBankStatuses())
                .thenThrow(new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE));

        assertUnavailable(precheck(1000));
        verify(openBankingClient, never()).getAvailableAmount(any(), any());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "903"})
    void 은행_코드가_없거나_목록에_없으면_점검이_아니라_503이다(String bankCode) throws Exception {
        when(userClient.getTransferAccount(USER_ID))
                .thenReturn(new TransferAccountResponse(FINTECH_USE_NUM, bankCode, NAME));

        assertUnavailable(precheck(1000));
        verify(openBankingClient, never()).getAvailableAmount(any(), any());
    }

    @Test
    void 은행_점검이면_BANK_MAINTENANCE다(CapturedOutput output) throws Exception {
        when(openBankingClient.getAvailableAmount(any(), any())).thenReturn(OptionalLong.empty());

        assertAnswer(precheck(1000), false, "BANK_MAINTENANCE");
        assertThat(output).contains("userId=7 reason=BANK_MAINTENANCE");
    }

    @ParameterizedTest
    @CsvSource({"4000000,true,", "4000001,false,DAILY_LIMIT_EXCEEDED"})
    void 오늘_대여와_갚기_출금을_합쳐_딱_한도까지만_통과한다(long amount, boolean ok, String reason) throws Exception {
        withdrawal(TransferKind.DISBURSE, 5_000_000, TransferStepStatus.SUCCEEDED, Instant.now());
        withdrawal(TransferKind.REPAY, 1_000_000, TransferStepStatus.SUCCEEDED, Instant.now());

        assertAnswer(precheck(amount), ok, reason);
    }

    @Test
    void 한도에서_막히면_user와_오픈뱅킹을_부르지_않는다() throws Exception {
        assertAnswer(precheck(LIMIT + 1), false, "DAILY_LIMIT_EXCEEDED");

        verifyNoInteractions(userClient, openBankingClient);
    }

    @Test
    void 아주_큰_금액이_합에서_넘쳐_통과하지_않는다() throws Exception {
        withdrawal(TransferKind.DISBURSE, 1, TransferStepStatus.SUCCEEDED, Instant.now());

        assertAnswer(precheck(Long.MAX_VALUE), false, "DAILY_LIMIT_EXCEEDED");
    }

    @ParameterizedTest
    @EnumSource(value = TransferStepStatus.class, names = {"REQUESTED", "UNKNOWN"})
    void 결과를_모르는_출금도_센다(TransferStepStatus stepStatus) throws Exception {
        withdrawal(TransferKind.DISBURSE, LIMIT, stepStatus, Instant.now());

        assertAnswer(precheck(1), false, "DAILY_LIMIT_EXCEEDED");
    }

    @Test
    void 거절된_출금은_세지_않는다() throws Exception {
        withdrawal(TransferKind.DISBURSE, LIMIT, TransferStepStatus.REJECTED, Instant.now());

        assertAnswer(precheck(LIMIT), true, null);
    }

    @Test
    void 다른_회원의_출금은_세지_않는다() throws Exception {
        long transferId = transfer(TransferKind.DISBURSE, 8L, LIMIT);
        step(transferId, TransferStepType.WITHDRAW, LIMIT, TransferStepStatus.SUCCEEDED, Instant.now());

        assertAnswer(precheck(LIMIT), true, null);
    }

    @ParameterizedTest
    @EnumSource(value = TransferStepType.class, names = {"DEPOSIT", "RETURN"})
    void 입금과_반환은_세지_않는다(TransferStepType type) throws Exception {
        long transferId = transfer(TransferKind.DISBURSE, USER_ID, LIMIT);
        step(transferId, type, LIMIT, TransferStepStatus.SUCCEEDED, Instant.now());

        assertAnswer(precheck(LIMIT), true, null);
    }

    @ParameterizedTest
    @CsvSource({"-1,true,", "0,false,DAILY_LIMIT_EXCEEDED"})
    void 하루는_한국_시각_0시부터다(long millisFromMidnight, boolean ok, String reason) throws Exception {
        Instant midnight = LocalDate.now(KST).atStartOfDay(KST).toInstant();
        withdrawal(TransferKind.DISBURSE, LIMIT, TransferStepStatus.SUCCEEDED, midnight.plusMillis(millisFromMidnight));

        assertAnswer(precheck(1), ok, reason);
    }

    @ParameterizedTest
    @CsvSource({",USER", "'',USER", "8,USER", "7,ADMIN", "7,"})
    void 회원_본인의_요청이_아니면_403이고_아무것도_부르지_않는다(String requesterId, String role) throws Exception {
        MockHttpServletRequestBuilder request = request("{\"userId\": 7, \"amount\": 1000}");
        if (requesterId != null) {
            request.header("X-User-Id", requesterId);
        }
        if (role != null) {
            request.header("X-User-Role", role);
        }

        mockMvc.perform(request).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        verifyNoInteractions(userClient, openBankingClient);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"userId\": 7, \"amount\": 0}", "{\"userId\": 7, \"amount\": -1}", "{\"userId\": 7}"})
    void 금액이_1보다_작거나_없으면_400이다(String body) throws Exception {
        mockMvc.perform(request(body).header("X-User-Id", "7").header("X-User-Role", "USER"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verifyNoInteractions(userClient, openBankingClient);
    }

    @Test
    void 서비스_토큰이_없으면_401이다() throws Exception {
        mockMvc.perform(post("/internal/transfers/precheck").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\": 7, \"amount\": 1000}")
                        .header("X-User-Id", "7").header("X-User-Role", "USER"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(userClient, openBankingClient);
    }

    @Test
    void user가_안_되면_503이고_오픈뱅킹을_부르지_않는다() throws Exception {
        when(userClient.getTransferAccount(USER_ID))
                .thenThrow(new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE));

        assertUnavailable(precheck(1000));
        verifyNoInteractions(openBankingClient);
    }

    @Test
    void 오픈뱅킹이_답하지_않으면_503이다() throws Exception {
        when(openBankingClient.getAvailableAmount(any(), any()))
                .thenThrow(new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE));

        assertUnavailable(precheck(1000));
    }

    private void banks(String bankA, String bankB) {
        when(openBankingClient.getBankStatuses()).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return List.of(new Bank("901", bankA), new Bank("902", bankB));
        });
    }

    private void available(long amount) {
        when(openBankingClient.getAvailableAmount(any(), any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return OptionalLong.of(amount);
        });
    }

    private ResultActions precheck(long amount) throws Exception {
        return mockMvc.perform(request("{\"userId\": 7, \"amount\": " + amount + "}")
                .header("X-User-Id", "7").header("X-User-Role", "USER"));
    }

    private static MockHttpServletRequestBuilder request(String body) {
        return post("/internal/transfers/precheck").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-Service-Token", "test-service-token");
    }

    private static void assertAnswer(ResultActions result, boolean ok, String reason) throws Exception {
        result.andExpect(status().isOk())
                .andExpect(content().json("{\"ok\": " + ok + ", \"reason\": "
                        + (reason == null ? "null" : "\"" + reason + "\"") + "}", JsonCompareMode.STRICT));
    }

    private static void assertUnavailable(ResultActions result) throws Exception {
        result.andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"))
                .andExpect(jsonPath("$.ok").doesNotExist());
    }

    private void withdrawal(TransferKind kind, long amount, TransferStepStatus status, Instant requestedAt) {
        step(transfer(kind, USER_ID, amount), TransferStepType.WITHDRAW, amount, status, requestedAt);
    }

    private long transfer(TransferKind kind, long senderId, long amount) {
        int no = ++serial;
        return transferRepository.save(Transfer.builder()
                .requestNo("T-" + no).idemKey("key-" + no).contractId((long) no).contractNo("L-" + no)
                .kind(kind).installmentId(kind == TransferKind.REPAY ? installment(no, amount) : null)
                .senderId(senderId).receiverId(99L).senderName(NAME).receiverName(NAME)
                .senderFintechUseNum(FINTECH_USE_NUM).receiverFintechUseNum(FINTECH_USE_NUM)
                .amount(amount).schedule("[{}]").requestedAt(Instant.now()).build()).getId();
    }

    private long installment(long contractId, long amount) {
        jdbcClient.sql("""
                insert into tb_rpmt_inst_d (ctrt_sn, ctrt_ver_no, doc_no, inst_no, inst_indct_nm, dudt_ymd,
                                            prn_clm_amt, int_clm_amt, stts_cd)
                values (?, 1, 'L-TEST', 1, '1', '2027-01-01', ?, 0, 'SCHEDULED')
                """).params(contractId, amount).update();
        return jdbcClient.sql("select sn from tb_rpmt_inst_d where ctrt_sn = ?").param(contractId)
                .query(Long.class).single();
    }

    private void step(long transferId, TransferStepType type, long amount, TransferStepStatus status,
                      Instant requestedAt) {
        long id = stepRepository.save(TransferStep.builder()
                .transferId(transferId).type(type).seq(1).bankTranId("M202612345U%09d".formatted(++serial))
                .fintechUseNum(FINTECH_USE_NUM).amount(amount).requestedAt(requestedAt).build()).getId();
        if (status != TransferStepStatus.REQUESTED) {
            Integer changed = transactionTemplate.execute(tx -> stepRepository.finish(id, status,
                    status == TransferStepStatus.SUCCEEDED ? requestedAt : null, "SVC:trade-service"));
            assertThat(changed).isEqualTo(1);
        }
    }
}
