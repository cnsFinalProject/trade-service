package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.event.OutboxRelay;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.dto.installment.InstallmentRepayRequest;
import com.br.trade.dto.installment.RepaymentResponse;
import com.br.trade.dto.openbanking.BankStatusListResponse.Bank;
import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferDelivery;
import com.br.trade.dto.transfer.ScheduleItem;
import com.br.trade.dto.transfer.TransferStatusResponse.Status;
import com.br.trade.event.ChangeAcceptedEvent;
import com.sun.net.httpserver.HttpServer;
import feign.RequestInterceptor;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** 상환 요청의 검사 순서와 같은 키 처리를 DB와 user 호출까지 확인한다. user는 실제 HTTP로 답하는 가짜 서버, 은행은 Mockito다. */
@SpringBootTest(properties = "SERVICE_TOKEN=test-service-token")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class RepaymentServiceTest {

    private static final long LENDER = 1L;
    private static final long BORROWER = 2L;
    private static final String LENDER_NAME = "가짜빌려줌";
    private static final String BORROWER_NAME = "가짜빌림";
    private static final String LENDER_FINTECH = "120202699999999999999901";
    private static final String BORROWER_FINTECH = "120202699999999999999902";
    private static final String TOKEN = "fake-approval-token";
    private static final String KEY_1 = "00000000-0000-0000-0000-000000000001";
    private static final String KEY_2 = "00000000-0000-0000-0000-000000000002";
    private static final String CONSUME = "/internal/approvals/consume";
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Seoul"));
    private static final TransferAnswer SUCCESS =
            new TransferAnswer(TransferDelivery.RECEIVED, "A0000", "000", "20270131140001456");

    private static final HttpServer userServer = startUserServer();
    /** 부른 차례대로 주소와 본문 */
    private static final List<String> userCalls = new CopyOnWriteArrayList<>();
    private static final AtomicInteger callsInTransaction = new AtomicInteger();
    /** 주소마다 「상태 본문」. 상태가 0이면 제한 시간(2초) 안에 답하지 않는다 */
    private static final Map<String, String> userAnswers = new ConcurrentHashMap<>();
    /** 승인 토큰 사용에 답하기 전에 할 일 */
    private static volatile Runnable beforeConsumeAnswer;

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    RepaymentService repaymentService;
    @Autowired
    ScheduleChangeService scheduleChangeService;
    @Autowired
    JdbcClient jdbcClient;
    @MockitoBean
    OpenBankingClient openBankingClient;
    /** 가짜 이벤트가 로컬 Compose의 Kafka로 나가지 않게 막는다. */
    @MockitoBean
    OutboxRelay outboxRelay;
    @MockitoSpyBean(name = "applicationTaskExecutor")
    ThreadPoolTaskExecutor taskExecutor;

    private int serial;

    /** Feign을 부르는 스레드에서 돌아, user를 부르는 때의 트랜잭션을 볼 수 있다. */
    @TestConfiguration
    static class TransactionCheck {
        @Bean
        RequestInterceptor transactionCheckInterceptor() {
            return template -> countInTransaction();
        }
    }

    @DynamicPropertySource
    static void userBaseUrl(DynamicPropertyRegistry registry) {
        registry.add("br.user.base-url", () -> "http://127.0.0.1:" + userServer.getAddress().getPort());
    }

    @BeforeEach
    void setUp() {
        // 변경으로 생긴 회차가 옛 회차를 가리키면 지워지지 않는다.
        jdbcClient.sql("UPDATE tb_rpmt_inst_d SET up_inst_sn = NULL").update();
        for (String table : List.of("tb_rmt_stp_d", "tb_rmt_t", "tb_rpmt_inst_d", "tb_otbx_evt_t")) {
            jdbcClient.sql("DELETE FROM " + table).update();
        }
        userCalls.clear();
        callsInTransaction.set(0);
        beforeConsumeAnswer = () -> { };
        userAnswers.clear();
        userAnswers.put(accountPath(BORROWER), "200 " + account(BORROWER_FINTECH, BORROWER_NAME, "902"));
        userAnswers.put(accountPath(LENDER), "200 " + account(LENDER_FINTECH, LENDER_NAME));
        userAnswers.put(CONSUME, "200 {\"valid\":true,\"reason\":null}");
        banks("Y", "Y");
        available(10_000);
        when(openBankingClient.withdraw(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any(), any()))
                .thenReturn(SUCCESS);
        when(openBankingClient.deposit(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any()))
                .thenReturn(SUCCESS);
    }

    @AfterEach
    void 로그에_토큰과_이름과_핀테크이용번호가_없고_user와_은행은_트랜잭션_밖에서_부른다(CapturedOutput output) {
        await().atMost(30, TimeUnit.SECONDS)
                .until(() -> taskExecutor.getActiveCount() == 0 && taskExecutor.getQueueSize() == 0);
        assertThat(output.getAll())
                .doesNotContain(TOKEN, LENDER_NAME, BORROWER_NAME, LENDER_FINTECH, BORROWER_FINTECH);
        assertThat(callsInTransaction).hasValue(0);
    }

    @AfterAll
    static void stopServer() {
        userServer.stop(0);
    }

    // 정상

    @ParameterizedTest(name = "{0}일 전 {1}")
    @CsvSource({"0, SCHEDULED", "1, SCHEDULED", "30, OVERDUE"})
    void 상환일이_된_회차는_은행이_답하기_전에_접수로_답한다(int daysAgo, String installmentStatus) {
        disbursed(10);
        long installmentId = installment(10, 1, TODAY.minusDays(daysAgo), installmentStatus);
        installment(10, 2, TODAY.plusMonths(1), "SCHEDULED");
        CountDownLatch bankMayAnswer = new CountDownLatch(1);
        when(openBankingClient.withdraw(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any(), any()))
                .thenAnswer(call -> {
                    countInTransaction();
                    awaitLatch(bankMayAnswer);
                    return SUCCESS;
                });
        try {
            RepaymentResponse response = repay(installmentId, KEY_1);

            assertThat(response.status()).isEqualTo(Status.REQUESTED);
            Map<String, Object> transfer = jdbcClient.sql("SELECT * FROM tb_rmt_t WHERE prps_cd = 'REPAY'")
                    .query().singleRow();
            Map<String, Object> step = jdbcClient.sql("SELECT * FROM tb_rmt_stp_d WHERE rmt_sn = ?")
                    .param(response.transferId()).query().singleRow();
            String bankTranId = (String) step.get("bank_dlng_id");
            assertThat(transfer).containsAllEntriesOf(Map.ofEntries(
                    Map.entry("sn", response.transferId()), Map.entry("idem_key", KEY_1),
                    Map.entry("dmnd_no", "R-" + TODAY.format(DateTimeFormatter.BASIC_ISO_DATE) + "-"
                            + bankTranId.substring(11)),
                    Map.entry("ctrt_sn", 10L), Map.entry("doc_no", "L-10-2"), Map.entry("inst_sn", installmentId),
                    Map.entry("sndr_mbr_sn", BORROWER), Map.entry("addrse_mbr_sn", LENDER),
                    Map.entry("sndr_nm", BORROWER_NAME), Map.entry("addrse_nm", LENDER_NAME),
                    Map.entry("tkmny_fntc_utztn_no", BORROWER_FINTECH),
                    Map.entry("dpst_fntc_utztn_no", LENDER_FINTECH), Map.entry("amt", 1000L),
                    Map.entry("stts_cd", "REQUESTED")));
            assertThat(step).containsAllEntriesOf(Map.of("stp_type_cd", "WITHDRAW",
                    "fntc_utztn_no", BORROWER_FINTECH, "amt", 1000L, "stts_cd", "REQUESTED"));
            assertThat(step.get("stp_seq")).hasToString("1");
            assertThat(userCalls).containsExactly(accountPath(BORROWER), accountPath(LENDER), CONSUME
                    + " {\"approvalToken\":\"" + TOKEN + "\",\"userId\":2,\"purpose\":\"REPAY\",\"targetId\":"
                    + installmentId + ",\"operationId\":\"" + KEY_1 + "\"}");
            verify(openBankingClient).getBankStatuses();
        } finally {
            bankMayAnswer.countDown();
        }
    }

    @Test
    void 출금과_입금이_한_번씩_나가고_마지막_회차면_완납까지_간다() {
        disbursed(10);
        long installmentId = installment(10, 1, TODAY, "SCHEDULED");

        long transferId = repay(installmentId, KEY_1).transferId();

        awaitStatus(transferId, "SUCCEEDED");
        verify(openBankingClient).withdraw(any(), any(), eq(transferId), eq(BORROWER_FINTECH), eq(1000L), eq(BORROWER),
                eq(BORROWER_NAME), eq(LENDER_NAME), isNull());
        verify(openBankingClient).deposit(any(), any(), eq(transferId), eq(LENDER_FINTECH), eq(1000L), eq(BORROWER),
                eq(BORROWER_NAME), isNull());
        assertThat(jdbcClient.sql("SELECT stts_cd FROM tb_rpmt_inst_d").query(String.class).single()).isEqualTo("PAID");
        assertThat(jdbcClient.sql("SELECT evt_type_cd FROM tb_otbx_evt_t ORDER BY sn").query(String.class).list())
                .containsExactly("repayment-recorded", "all-paid", "signal");
    }

    @Test
    void 은행에_보내는_일을_맡기지_못해도_접수로_답한다(CapturedOutput output) {
        long installmentId = payable();
        doThrow(new TaskRejectedException("가짜 거절")).when(taskExecutor).execute(any());

        RepaymentResponse response = repay(installmentId, KEY_1);

        assertThat(response.status()).isEqualTo(Status.REQUESTED);
        assertThat(status(response.transferId())).isEqualTo("REQUESTED");
        verifyNotSent();
        assertThat(output.getAll()).containsPattern(
                "ERROR .*RepaymentService .*transferId=" + response.transferId() + " .*TaskRejectedException");
    }

    // 거절

    @Test
    void 당사자와_역할이_아니면_거절한다() {
        long installmentId = payable();

        assertRejected(BORROWER, installmentId + 100, 1000, 403, "NOT_PARTY", Map.of());
        assertRejected(3L, installmentId, 1000, 403, "NOT_PARTY", Map.of());
        assertRejected(LENDER, installmentId, 1000, 403, "ROLE_NOT_ALLOWED", Map.of());
        assertThat(userCalls).isEmpty();
    }

    @Test
    void 회차가_있는데_대여_송금이_없으면_갚기를_받지_않는다() {
        long installmentId = installment(10, 1, TODAY, "SCHEDULED");

        assertThatThrownBy(() -> repay(installmentId, KEY_1)).isInstanceOf(IllegalStateException.class);

        assertNothingSaved();
        assertThat(userCalls).isEmpty();
    }

    @ParameterizedTest(name = "{0} {1}일 뒤 {2}원 → {4}")
    @CsvSource({
            "PAID, 0, 1000, 409, INSTALLMENT_NOT_PAYABLE", "SUPERSEDED, 0, 1000, 409, INSTALLMENT_NOT_PAYABLE",
            "PAID, 0, 999, 409, INSTALLMENT_NOT_PAYABLE",
            "OVERDUE, -1, 999, 409, INVALID_STATE", "SCHEDULED, 1, 1001, 409, INVALID_STATE",
            "SCHEDULED, 1, 1000, 422, INSTALLMENT_NOT_DUE"})
    void 갚을_수_없는_회차면_user를_부르지_않고_앞의_이유로_거절한다(String installmentStatus, int days, long amount, int http,
                                                     String code) {
        disbursed(10);
        long installmentId = installment(10, 1, TODAY.plusDays(days), installmentStatus);

        assertRejected(BORROWER, installmentId, amount, http, code, switch (code) {
            case "INVALID_STATE" -> Map.of("status", installmentStatus);
            case "INSTALLMENT_NOT_DUE" -> Map.of("dueDate", TODAY.plusDays(1).toString());
            default -> Map.of();
        });
        assertThat(userCalls).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"REQUESTED", "UNKNOWN", "RETURN_HELD"})
    void 결과를_모르는_갚기가_있으면_다른_회차도_거절하되_상환일을_먼저_본다(String pending) {
        long first = payable();
        long due = installment(10, 2, TODAY, "SCHEDULED");
        long notDue = installment(10, 3, TODAY.plusDays(1), "SCHEDULED");
        long transferId = saved("REPAY", 10, first, KEY_2, pending);

        assertRejection(BORROWER, due, 1000, 409, "REPAYMENT_IN_PROGRESS", Map.of("transferId", transferId));
        assertRejection(BORROWER, notDue, 1000, 422, "INSTALLMENT_NOT_DUE",
                Map.of("dueDate", TODAY.plusDays(1).toString()));

        assertThat(repaymentCount()).isEqualTo(1);
        verifyNotSent();
        assertThat(userCalls).isEmpty();
    }

    @ParameterizedTest(name = "{0}번 {1}")
    @CsvSource(delimiter = '|', value = {
            "2 | 403 {\"code\":\"FORBIDDEN\",\"message\":\"가짜\"}", "1 | 403 {\"code\":\"FORBIDDEN\",\"message\":\"가짜\"}",
            "2 | 404 {\"code\":\"MEMBER_NOT_FOUND\",\"message\":\"가짜\"}",
            "1 | 404 {\"code\":\"MEMBER_NOT_FOUND\",\"message\":\"가짜\"}",
            "2 | 409 {\"code\":\"INVALID_STATE\",\"message\":\"가짜\"}", "1 | 409 {\"code\":\"INVALID_STATE\",\"message\":\"가짜\"}",
            "2 | 500 {}", "1 | 500 {}", "2 | 0 {}", "1 | 0 {}",
            "1 | 200 {\"fintechUseNum\":\"12020269999999999999990\",\"holderName\":\"가짜\"}",
            "1 | 200 {\"fintechUseNum\":\"120202699999999999999901\",\"holderName\":\" \"}",
            "1 | 200 {\"fintechUseNum\":\"120202699999999999999901\"}"})
    void 한_사람이라도_주계좌를_못_받으면_이유와_상관없이_503이다(long userId, String answer, CapturedOutput output) {
        long installmentId = payable();
        userAnswers.put(accountPath(userId), answer);

        assertRejected(BORROWER, installmentId, 1000, 503, "UPSTREAM_UNAVAILABLE", Map.of());

        assertNotConsumed();
        assertThat(output.getAll()).containsPattern("WARN .*installmentId=" + installmentId + " userId=" + userId);
    }

    @ParameterizedTest
    @CsvSource({"50, true", "51, false"})
    void 예금주는_50자까지만_받는다(int length, boolean accepted) {
        long installmentId = payable();
        userAnswers.put(accountPath(LENDER), "200 " + account(LENDER_FINTECH, "가".repeat(length)));

        if (accepted) {
            assertThat(repay(installmentId, KEY_1).status()).isEqualTo(Status.REQUESTED);
        } else {
            assertRejected(BORROWER, installmentId, 1000, 503, "UPSTREAM_UNAVAILABLE", Map.of());
        }
    }

    @Test
    void 두_계좌가_같거나_한도를_넘거나_잔액이_모자라거나_점검이면_승인_토큰을_쓰지_않고_거절한다() {
        long installmentId = payable();

        available(999);
        assertRejected(BORROWER, installmentId, 1000, 422, "INSUFFICIENT_BALANCE", Map.of());
        when(openBankingClient.getAvailableAmount(any(), any())).thenReturn(OptionalLong.empty());
        assertRejected(BORROWER, installmentId, 1000, 503, "BANK_MAINTENANCE", Map.of());

        // 한도를 다 쓴 다른 계약의 송금. 점검보다 한도를 먼저 본다
        long spent = saved("DISBURSE", 11, null, KEY_2, "SUCCEEDED");
        step(spent, "WITHDRAW", 10_000_000);
        assertRejection(BORROWER, installmentId, 1000, 422, "DAILY_LIMIT_EXCEEDED", Map.of());

        // 두 계좌가 같은 것을 한도보다 먼저 본다
        userAnswers.put(accountPath(LENDER), "200 " + account(BORROWER_FINTECH, LENDER_NAME));
        assertRejection(BORROWER, installmentId, 1000, 422, "SAME_ACCOUNT", Map.of());

        assertThat(repaymentCount()).isZero();
        assertNotConsumed();
        verifyNotSent();
    }

    @ParameterizedTest(name = "빌려준 사람 은행 {0}, 빌린 사람 은행 {1}")
    @CsvSource({"Y, E", "E, Y", "E, E"})
    void 한_사람_은행이라도_점검이면_거절하고_열린_뒤_같은_키로_다시_보내면_접수된다(String lenderBank, String borrowerBank) {
        long installmentId = payable();
        banks(lenderBank, borrowerBank);

        assertRejected(BORROWER, installmentId, 1000, 503, "BANK_MAINTENANCE", Map.of());
        assertThat(userCalls).containsExactly(accountPath(BORROWER), accountPath(LENDER));
        verify(openBankingClient).getBankStatuses();
        verify(openBankingClient, never()).getAvailableAmount(any(), any());

        banks("Y", "Y");

        assertThat(repay(installmentId, KEY_1).status()).isEqualTo(Status.REQUESTED);
    }

    @Test
    void 은행_상태를_받지_못하면_503이고_승인_토큰을_쓰지_않는다() {
        long installmentId = payable();
        when(openBankingClient.getBankStatuses())
                .thenThrow(new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE));

        assertRejected(BORROWER, installmentId, 1000, 503, "UPSTREAM_UNAVAILABLE", Map.of());

        assertNotConsumed();
    }

    @Test
    void 빌려준_사람_은행_코드가_목록에_없으면_503이고_승인_토큰을_쓰지_않는다() {
        long installmentId = payable();
        userAnswers.put(accountPath(LENDER), "200 " + account(LENDER_FINTECH, LENDER_NAME, "903"));

        assertRejected(BORROWER, installmentId, 1000, 503, "UPSTREAM_UNAVAILABLE", Map.of());

        assertNotConsumed();
    }

    @Test
    void 승인_토큰이_맞지_않으면_거절하고_같은_키로_다시_오면_새로_검사한다() {
        long installmentId = payable();
        userAnswers.put(CONSUME, "200 {\"valid\":false,\"reason\":\"TOKEN_EXPIRED\"}");
        assertRejected(BORROWER, installmentId, 1000, 403, "PIN_APPROVAL_INVALID", Map.of());

        userAnswers.put(CONSUME, "200 {\"valid\":true}");

        assertThat(repay(installmentId, KEY_1).status()).isEqualTo(Status.REQUESTED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0 {}", "500 {}", "400 {\"code\":\"VALIDATION_FAILED\",\"message\":\"가짜\"}", "200 {}", "200 ",
            "200 깨진 본문"})
    void 승인을_확인하지_못하면_503이고_같은_키로_다시_보내면_접수된다(String answer) {
        long installmentId = payable();
        userAnswers.put(CONSUME, answer);
        assertRejected(BORROWER, installmentId, 1000, 503, "UPSTREAM_UNAVAILABLE", Map.of());

        userAnswers.put(CONSUME, "200 {\"valid\":true}");

        assertThat(repay(installmentId, KEY_1).status()).isEqualTo(Status.REQUESTED);
        assertThat(userCalls.stream().filter(call -> call.startsWith(CONSUME)).distinct()).hasSize(1);
    }

    // 같은 키

    @ParameterizedTest
    @CsvSource({"REQUESTED, REQUESTED", "UNKNOWN, CONFIRMING", "RETURN_HELD, CONFIRMING", "SUCCEEDED, COMPLETED",
            "FAILED, FAILED"})
    void 같은_키면_토큰이_달라도_첫_송금의_지금_상태로_답하고_아무것도_부르지_않는다(String saved, Status expected) {
        long installmentId = payable();
        long transferId = saved("REPAY", 10, installmentId, KEY_1, saved);

        assertThat(repaymentService.repay(BORROWER, installmentId, KEY_1,
                new InstallmentRepayRequest("other-token", 1000L))).isEqualTo(new RepaymentResponse(transferId, expected));

        assertThat(repaymentCount()).isEqualTo(1);
        assertThat(userCalls).isEmpty();
        verifyNotSent();
    }

    @Test
    void 같은_키인데_회차나_금액이_다르거나_대여_송금의_키면_422다() {
        long first = payable();
        long second = installment(10, 2, TODAY, "SCHEDULED");
        saved("REPAY", 10, first, KEY_1, "FAILED");
        saved("DISBURSE", 11, null, KEY_2, "SUCCEEDED");

        assertRejection(KEY_1, BORROWER, second, 1000, 422, "IDEMPOTENCY_KEY_REUSED", Map.of());
        assertRejection(KEY_1, BORROWER, first, 999, 422, "IDEMPOTENCY_KEY_REUSED", Map.of());
        assertRejection(KEY_2, BORROWER, first, 1000, 422, "IDEMPOTENCY_KEY_REUSED", Map.of());
        assertThat(userCalls).isEmpty();
    }

    @Test
    void 다른_회원의_같은_키는_따로_처리하고_실패한_갚기_뒤에는_새_키로_다시_갚는다() {
        long installmentId = payable();
        // 대여 송금은 1번이 KEY_1로 보냈다
        jdbcClient.sql("UPDATE tb_rmt_t SET idem_key = ?").param(KEY_1).update();
        long failed = saved("REPAY", 10, installmentId, KEY_2, "FAILED");

        RepaymentResponse response = repay(installmentId, KEY_1);

        assertThat(response.status()).isEqualTo(Status.REQUESTED);
        assertThat(response.transferId()).isNotEqualTo(failed);
    }

    @ParameterizedTest
    @ValueSource(strings = {"INSUFFICIENT_BALANCE", "REPAYMENT_IN_PROGRESS", "PIN_APPROVAL_INVALID"})
    void 검사하는_사이_같은_키의_첫_요청이_접수되면_거절_대신_그_송금으로_답한다(String instead) {
        long installmentId = payable();
        List<Long> first = new ArrayList<>();
        Runnable firstAccepted = () -> first.add(saved("REPAY", 10, installmentId, KEY_1, "REQUESTED"));
        if (instead.equals("INSUFFICIENT_BALANCE")) {
            when(openBankingClient.getAvailableAmount(any(), any())).thenAnswer(call -> {
                firstAccepted.run();
                return OptionalLong.of(0);
            });
        } else {
            beforeConsumeAnswer = firstAccepted;
            if (instead.equals("PIN_APPROVAL_INVALID")) {
                userAnswers.put(CONSUME, "200 {\"valid\":false,\"reason\":\"ALREADY_USED\"}");
            }
        }

        RepaymentResponse response = repay(installmentId, KEY_1);

        assertThat(response).isEqualTo(new RepaymentResponse(first.getFirst(), Status.REQUESTED));
        assertThat(repaymentCount()).isEqualTo(1);
        verifyNotSent();
    }

    // 동시에. 둘 다 승인까지 온 뒤에 답해 저장에서 겹치게 한다

    @Test
    void 같은_키_둘이_겹치면_송금은_하나이고_둘_다_같은_번호를_받는다() throws Exception {
        long installmentId = payable();

        List<Object> results = together(() -> repay(installmentId, KEY_1), () -> repay(installmentId, KEY_1));

        assertThat(results).allSatisfy(result -> assertThat(result).isInstanceOf(RepaymentResponse.class));
        long transferId = ((RepaymentResponse) results.getFirst()).transferId();
        assertThat(((RepaymentResponse) results.getLast()).transferId()).isEqualTo(transferId);
        assertThat(repaymentCount()).isEqualTo(1);
        awaitStatus(transferId, "SUCCEEDED");
        verify(openBankingClient).withdraw(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void 같은_계약의_다른_키_둘이_겹치면_하나만_접수된다(boolean sameInstallment) throws Exception {
        long first = payable();
        long second = sameInstallment ? first : installment(10, 2, TODAY, "SCHEDULED");

        List<Object> results = together(() -> repay(first, KEY_1), () -> repay(second, KEY_2));

        assertThat(results).filteredOn(RepaymentResponse.class::isInstance).hasSize(1);
        assertThat(results).filteredOn(BusinessException.class::isInstance).singleElement()
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isIn(TradeErrorCode.REPAYMENT_IN_PROGRESS, TradeErrorCode.INSTALLMENT_NOT_PAYABLE);
        assertThat(repaymentCount()).isEqualTo(1);
    }

    @Test
    void 다른_계약의_회차에_같은_키_둘이_겹치면_하나는_접수되고_하나는_422다() throws Exception {
        long first = payable();
        disbursed(11);
        long other = installment(11, 1, TODAY, "SCHEDULED");

        List<Object> results = together(() -> repay(first, KEY_1), () -> repay(other, KEY_1));

        assertThat(results).filteredOn(RepaymentResponse.class::isInstance).hasSize(1);
        assertThat(results).filteredOn(BusinessException.class::isInstance).singleElement()
                .extracting(e -> ((BusinessException) e).getErrorCode().name()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(repaymentCount()).isEqualTo(1);
    }

    @Test
    void 일정이_먼저_바뀌면_옛_회차로_들어온_갚기를_거절한다() {
        long old = payable();
        beforeConsumeAnswer = () -> changeSchedule("1-1", TODAY.plusDays(1));

        assertThatThrownBy(() -> repay(old, KEY_1)).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(TradeErrorCode.INSTALLMENT_NOT_PAYABLE));
        assertThat(repaymentCount()).isZero();
    }

    @Test
    void 바뀐_회차를_갚으면_새_차용증_번호로_알리고_완납에는_전후_회차가_모두_실린다() {
        disbursed(10);
        long first = saved("REPAY", 10, installment(10, 1, TODAY.minusMonths(1), "PAID"), "old-key", "SUCCEEDED");
        step(first, "WITHDRAW", 1000);
        step(first, "DEPOSIT", 1000);
        installment(10, 2, TODAY, "SCHEDULED");
        changeSchedule("2-1", TODAY);
        long changed = jdbcClient.sql("SELECT sn FROM tb_rpmt_inst_d WHERE inst_indct_nm = '2-1'")
                .query(Long.class).single();

        awaitStatus(repay(changed, KEY_1).transferId(), "SUCCEEDED");

        assertThat(eventBody("repayment-recorded")).contains("L-10-3").doesNotContain("L-10-2");
        assertThat(eventBody("all-paid")).containsPattern("\"label\": ?\"1\"").containsPattern("\"label\": ?\"2-1\"");
    }

    private void changeSchedule(String label, LocalDate dueDate) {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(ChangeAcceptedEvent.TOPIC, 0, 0, "10", "{}");
        record.headers().add("eventId", UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
        scheduleChangeService.apply(record, new ChangeAcceptedEvent(10L, 31L, 3, "L-10-3",
                List.of(new ScheduleItem(label, dueDate, 1000L))));
    }

    private String eventBody(String type) {
        return jdbcClient.sql("SELECT telgm_cn FROM tb_otbx_evt_t WHERE evt_type_cd = ?").param(type)
                .query(String.class).single();
    }

    private List<Object> together(Supplier<Object> one, Supplier<Object> two)
            throws Exception {
        CountDownLatch bothConsuming = new CountDownLatch(2);
        beforeConsumeAnswer = () -> {
            bothConsuming.countDown();
            awaitLatch(bothConsuming);
        };
        try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
            List<Future<Object>> calls = new ArrayList<>();
            for (Supplier<Object> request : List.of(one, two)) {
                calls.add(callers.submit(() -> {
                    try {
                        return request.get();
                    } catch (RuntimeException e) {
                        return e;
                    }
                }));
            }
            List<Object> results = List.of(calls.getFirst().get(30, TimeUnit.SECONDS),
                    calls.getLast().get(30, TimeUnit.SECONDS));
            assertThat(bothConsuming.getCount()).isZero();
            return results;
        }
    }

    private RepaymentResponse repay(long installmentId, String idemKey) {
        return repaymentService.repay(BORROWER, installmentId, idemKey, new InstallmentRepayRequest(TOKEN, 1000L));
    }

    private void assertRejected(long userId, long installmentId, long amount, int http, String code,
                                Map<String, Object> details) {
        assertRejection(userId, installmentId, amount, http, code, details);
        assertNothingSaved();
    }

    private void assertRejection(long userId, long installmentId, long amount, int http, String code,
                                 Map<String, Object> details) {
        assertRejection(KEY_1, userId, installmentId, amount, http, code, details);
    }

    private void assertRejection(String idemKey, long userId, long installmentId, long amount, int http, String code,
                                 Map<String, Object> details) {
        BusinessException e = catchThrowableOfType(BusinessException.class, () -> repaymentService.repay(
                userId, installmentId, idemKey, new InstallmentRepayRequest(TOKEN, amount)));
        assertThat(e.getErrorCode().name()).isEqualTo(code);
        assertThat(e.getErrorCode().status().value()).isEqualTo(http);
        assertThat(e.getDetails()).isEqualTo(details);
    }

    private void assertNothingSaved() {
        assertThat(repaymentCount()).isZero();
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM tb_rmt_stp_d s JOIN tb_rmt_t t ON t.sn = s.rmt_sn"
                + " WHERE t.prps_cd = 'REPAY'").query(Long.class).single()).isZero();
        verifyNotSent();
    }

    private void assertNotConsumed() {
        assertThat(userCalls).noneMatch(call -> call.startsWith(CONSUME));
    }

    private void verifyNotSent() {
        verify(openBankingClient, never())
                .withdraw(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any(), any());
    }

    /** 빌려준 사람은 901, 빌린 사람은 902다. */
    private void banks(String lenderBank, String borrowerBank) {
        // when(...)으로 다시 걸면 앞의 가짜 응답이 한 번 실행되지만 부른 횟수에는 들어가지 않는다
        when(openBankingClient.getBankStatuses()).thenAnswer(call -> {
            countInTransaction();
            return List.of(new Bank("901", lenderBank), new Bank("902", borrowerBank));
        });
    }

    private void available(long amount) {
        when(openBankingClient.getAvailableAmount(any(), eq(BORROWER_FINTECH))).thenAnswer(call -> {
            countInTransaction();
            return OptionalLong.of(amount);
        });
    }

    private long repaymentCount() {
        return jdbcClient.sql("SELECT COUNT(*) FROM tb_rmt_t WHERE prps_cd = 'REPAY'").query(Long.class).single();
    }

    private String status(long transferId) {
        return jdbcClient.sql("SELECT stts_cd FROM tb_rmt_t WHERE sn = ?").param(transferId)
                .query(String.class).single();
    }

    private void awaitStatus(long transferId, String expected) {
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(transferId).equals(expected));
    }

    /** 대여 송금이 끝났고 오늘이 상환일인 회차가 하나 있는 계약 10. */
    private long payable() {
        disbursed(10);
        return installment(10, 1, TODAY, "SCHEDULED");
    }

    private void disbursed(long contractId) {
        long id = saved("DISBURSE", contractId, null, null, "SUCCEEDED");
        step(id, "WITHDRAW", 1000);
        step(id, "DEPOSIT", 1000);
    }

    /** 대여 송금은 1번 → 2번, 갚기는 2번 → 1번. 멱등 키를 준 대여 송금은 2번이 다른 계약에서 보낸 것이다. */
    private long saved(String kind, long contractId, Long installmentId, String idemKey, String status) {
        serial++;
        boolean byLender = kind.equals("DISBURSE") && idemKey == null;
        jdbcClient.sql("""
                INSERT INTO tb_rmt_t (dmnd_no, idem_key, ctrt_sn, doc_no, prps_cd, inst_sn, sndr_mbr_sn, addrse_mbr_sn,
                                      sndr_nm, addrse_nm, tkmny_fntc_utztn_no, dpst_fntc_utztn_no, amt, schdl_cn,
                                      stts_cd, dmnd_dt, cmptn_dt)
                VALUES (?, ?, ?, 'L-TEST', ?, ?, ?, ?, ?, ?, ?, ?, 1000, '[{}]', ?, UTC_TIMESTAMP(3), ?)""")
                .params("T-TEST-" + serial, idemKey == null ? "disburse-" + serial : idemKey, contractId, kind,
                        installmentId, byLender ? LENDER : BORROWER, byLender ? BORROWER : LENDER,
                        byLender ? LENDER_NAME : BORROWER_NAME, byLender ? BORROWER_NAME : LENDER_NAME,
                        byLender ? LENDER_FINTECH : BORROWER_FINTECH, byLender ? BORROWER_FINTECH : LENDER_FINTECH,
                        status, status.equals("SUCCEEDED") ? "2026-12-01 00:00:00" : null).update();
        return jdbcClient.sql("SELECT MAX(sn) FROM tb_rmt_t").query(Long.class).single();
    }

    private void step(long transferId, String type, long amount) {
        jdbcClient.sql("""
                INSERT INTO tb_rmt_stp_d (rmt_sn, stp_type_cd, stp_seq, bank_dlng_id, fntc_utztn_no, amt, stts_cd,
                                          dmnd_dt, cmptn_dt)
                VALUES (?, ?, 1, ?, ?, ?, 'SUCCEEDED', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""")
                .params(transferId, type, "M202612345U9%08d".formatted(++serial), BORROWER_FINTECH, amount).update();
    }

    private long installment(long contractId, int no, LocalDate dueDate, String status) {
        int paid = status.equals("PAID") ? 1000 : 0;
        jdbcClient.sql("""
                INSERT INTO tb_rpmt_inst_d (ctrt_sn, ctrt_ver_no, doc_no, inst_no, inst_indct_nm, dudt_ymd,
                                            prn_clm_amt, int_clm_amt, pay_prn_amt, stts_cd)
                VALUES (?, 2, ?, ?, ?, ?, 1000, 0, ?, ?)""")
                .params(contractId, "L-" + contractId + "-2", no, String.valueOf(no), dueDate, paid, status).update();
        return jdbcClient.sql("SELECT MAX(sn) FROM tb_rpmt_inst_d").query(Long.class).single();
    }

    private static String accountPath(long userId) {
        return "/internal/users/" + userId + "/transfer-account";
    }

    private static String account(String fintechUseNum, String holderName) {
        return account(fintechUseNum, holderName, "901");
    }

    private static String account(String fintechUseNum, String holderName, String bankCode) {
        return "{\"fintechUseNum\":\"" + fintechUseNum + "\",\"bankCode\":\"" + bankCode + "\",\"holderName\":\""
                + holderName + "\"}";
    }

    private static void countInTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            callsInTransaction.incrementAndGet();
        }
    }

    private static HttpServer startUserServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(Executors.newCachedThreadPool(task -> {
                Thread thread = new Thread(task);
                thread.setDaemon(true);
                return thread;
            }));
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                userCalls.add((path + " " + request).strip());
                String[] answer = userAnswers.get(path).split(" ", 2);
                if (path.equals(CONSUME)) {
                    beforeConsumeAnswer.run();
                }
                int status = Integer.parseInt(answer[0]);
                if (status == 0) {
                    awaitLatch(new CountDownLatch(1), 3);
                }
                byte[] body = answer[1].getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status == 0 ? 200 : status, body.length == 0 ? -1 : body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        awaitLatch(latch, 30);
    }

    private static void awaitLatch(CountDownLatch latch, int seconds) {
        try {
            latch.await(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
