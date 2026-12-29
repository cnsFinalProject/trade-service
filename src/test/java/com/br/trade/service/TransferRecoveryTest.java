package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.br.common.event.OutboxRelay;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.client.UserClient;
import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferDelivery;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepType;
import com.br.trade.repository.TransferStepRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** F-TR-23 확인 중 송금 정리를 조회부터 DB까지 확인한다. 은행만 가짜다. */
@SpringBootTest
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class TransferRecoveryTest {

    private static final String SENDER_NAME = "가짜보냄";
    private static final String RECEIVER_NAME = "가짜받음";
    private static final String SENDER_FINTECH = "120202699999999999999901";
    private static final String RECEIVER_FINTECH = "120202699999999999999902";
    /** 재반환을 누른 때의 주계좌 */
    private static final String PRIMARY_FINTECH = "120202699999999999999903";
    private static final TransferAnswer SUCCESS = received("A0000", "000");
    private static final TransferAnswer REJECTED = received("A0002", "423");
    private static final TransferAnswer NOT_FOUND = received("A0000", "813");
    private static final TransferAnswer MAINTENANCE = received("A0002", "143");
    private static final TransferAnswer PROCESSING = received("A0001", "400");
    private static final TransferAnswer NO_RESPONSE = TransferAnswer.without(TransferDelivery.NO_RESPONSE);

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    TransferRecoveryScheduler scheduler;
    @Autowired
    TransferRecoveryService recoveryService;
    @Autowired
    TransferResultService resultService;
    @Autowired
    TransferStepRepository stepRepository;
    @Autowired
    JdbcClient jdbcClient;
    @MockitoBean
    OpenBankingClient openBankingClient;
    /** user가 꺼져 있어도 되는지(부르지 않는지) 본다. contract를 부르는 코드는 trade에 없다. */
    @MockitoBean
    UserClient userClient;
    /** 가짜 EVT-03이 로컬 Compose의 Kafka로 나가지 않게 막는다. */
    @MockitoBean
    OutboxRelay outboxRelay;

    private final AtomicInteger bankCallsInTransaction = new AtomicInteger();
    private int serial;

    @BeforeEach
    void setUp() {
        for (String table : List.of("tb_rpmt_inst_d", "tb_rmt_stp_d", "tb_rmt_t", "tb_otbx_evt_t")) {
            jdbcClient.sql("DELETE FROM " + table).update();
        }
        jdbcClient.sql("ALTER SEQUENCE sq_bank_dlng_id RESTART WITH 1").update();
    }

    @AfterEach
    void 로그에_이름과_핀테크이용번호가_없고_은행은_트랜잭션_밖에서_부르고_user는_안_부른다(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(SENDER_NAME, RECEIVER_NAME, SENDER_FINTECH, RECEIVER_FINTECH,
                PRIMARY_FINTECH);
        assertThat(bankCallsInTransaction).hasValue(0);
        verifyNoInteractions(userClient);
    }

    @ParameterizedTest
    @CsvSource({"WITHDRAW, REQUESTED", "WITHDRAW, UNKNOWN", "DEPOSIT, UNKNOWN", "RETURN, REQUESTED"})
    void 조회에_단계에_저장된_종류와_번호와_요청_시각과_금액을_그대로_넘긴다(TransferStepType type, String status) {
        inquiryAnswers(PROCESSING);
        long id = transfer("UNKNOWN");
        Instant requestedAt = Instant.now().minusSeconds(86_400).truncatedTo(ChronoUnit.MILLIS);
        String bankTranId = step(id, type.name(), 1, status, SENDER_FINTECH, requestedAt);

        confirmAll();

        verify(openBankingClient).inquireResult(type, bankTranId, requestedAt, 1000);
        verifyNoMoreInteractions(openBankingClient);
    }

    @Test
    void 출금이_조회로_성공하면_입금까지_이어서_끝내고_회차와_알림을_만든다() {
        inquiryAnswers(SUCCESS);
        depositAnswers(SUCCESS);
        long id = transfer("UNKNOWN");
        step(id, "WITHDRAW", 1, "UNKNOWN");

        confirmAll();

        assertThat(state(id)).isEqualTo("SUCCEEDED null | WITHDRAW 1 SUCCEEDED, DEPOSIT 1 SUCCEEDED");
        assertThat(count("tb_rpmt_inst_d")).isEqualTo(1);
        assertThat(count("tb_otbx_evt_t")).isEqualTo(1);
        verifyCalls(1, 1, 0);
        verify(openBankingClient).deposit(any(), any(), anyLong(),
                eq(RECEIVER_FINTECH), anyLong(), anyLong(), any(), isNull());
    }

    @ParameterizedTest(name = "{0} + {1} → {2}")
    @CsvSource(nullValues = "null", value = {
            "A0000, 813, FAILED null",
            "A0002, 422, FAILED INSUFFICIENT_BALANCE",
            "A0002, 423, FAILED ACCOUNT_SUSPENDED"})
    void 출금이_안_들어갔거나_거절이면_송금을_실패로_끝낸다(String rspCode, String bankRspCode, String transfer) {
        inquiryAnswers(received(rspCode, bankRspCode));
        long id = transfer("REQUESTED");
        step(id, "WITHDRAW", 1, "REQUESTED");

        confirmAll();

        assertThat(state(id)).isEqualTo(transfer + " | WITHDRAW 1 REJECTED");
        assertThat(count("tb_otbx_evt_t")).isEqualTo(1);
        verifyCalls(1, 0, 0);
    }

    @Test
    void 입금이_조회로_성공하면_송금을_끝낸다() {
        inquiryAnswers(SUCCESS);
        long id = depositing("UNKNOWN");

        confirmAll();

        assertThat(state(id)).isEqualTo("SUCCEEDED null | WITHDRAW 1 SUCCEEDED, DEPOSIT 1 SUCCEEDED");
        assertThat(count("tb_rpmt_inst_d")).isEqualTo(1);
        assertThat(count("tb_otbx_evt_t")).isEqualTo(1);
        verifyCalls(1, 0, 0);
    }

    @Test
    void 입금이_조회에서_거절이면_보낸_사람에게_반환까지_한다() {
        inquiryAnswers(REJECTED);
        returnAnswers(SUCCESS);
        long id = depositing("UNKNOWN");

        confirmAll();

        assertThat(state(id)).isEqualTo("FAILED DEPOSIT_REJECTED_RETURNED"
                + " | WITHDRAW 1 SUCCEEDED, DEPOSIT 1 REJECTED, RETURN 1 SUCCEEDED");
        assertThat(count("tb_otbx_evt_t")).isEqualTo(1);
        verifyCalls(1, 0, 1);
    }

    @ParameterizedTest(name = "{0} + {1} → {2}")
    @CsvSource(nullValues = "null", value = {
            "A0000, 000, FAILED DEPOSIT_REJECTED_RETURNED, SUCCEEDED, 1",
            "A0002, 423, RETURN_HELD null, REJECTED, 0",
            "A0000, 813, REQUESTED null, REJECTED, 0"})
    void 반환도_조회로_확정한다(String rspCode, String bankRspCode, String transfer, String step, long events) {
        inquiryAnswers(received(rspCode, bankRspCode));
        long id = returning("UNKNOWN", "UNKNOWN");

        confirmAll();

        assertThat(state(id)).isEqualTo(
                transfer + " | WITHDRAW 1 SUCCEEDED, DEPOSIT 1 REJECTED, RETURN 1 " + step);
        assertThat(count("tb_otbx_evt_t")).isEqualTo(events);
        verifyCalls(1, 0, 0);
    }

    @Test
    void 처음_모름이면_저장하고_계속_모름이면_저장도_로그도_없다(CapturedOutput output) {
        inquiryAnswers(PROCESSING, NO_RESPONSE, PROCESSING);
        long id = depositing("REQUESTED");
        jdbcClient.sql("UPDATE tb_rmt_t SET stts_cd = 'REQUESTED'").update();

        confirmAll();

        String unknown = "UNKNOWN null | WITHDRAW 1 SUCCEEDED, DEPOSIT 1 UNKNOWN";
        assertThat(state(id)).isEqualTo(unknown);
        List<Map<String, Object>> steps = steps();
        int statusLogs = output.getAll().split("송금 상태", -1).length;

        confirmAll();
        confirmAll();

        assertThat(state(id)).isEqualTo(unknown);
        assertThat(steps()).isEqualTo(steps);
        assertThat(output.getAll().split("송금 상태", -1)).hasSize(statusLogs);
        verifyCalls(3, 0, 0);
    }

    @Test
    void 조회에서_안_들어온_입금은_새_번호로_다시_보내_끝낸다() {
        inquiryAnswers(NOT_FOUND);
        depositAnswers(SUCCESS);
        long id = depositing("UNKNOWN");

        round();

        assertThat(state(id)).isEqualTo(
                "SUCCEEDED null | WITHDRAW 1 SUCCEEDED, DEPOSIT 1 REJECTED, DEPOSIT 2 SUCCEEDED");
        verifyCalls(1, 1, 0);
        verify(openBankingClient).deposit(eq("M202612345U000000001"), any(), eq(id), eq(RECEIVER_FINTECH), eq(1000L),
                eq(7L), eq(SENDER_NAME), isNull());
        assertThat(count("tb_otbx_evt_t")).isEqualTo(1);
    }

    @Test
    void 조회에서_안_들어온_반환은_새_번호로_다시_반환한다() {
        inquiryAnswers(NOT_FOUND);
        returnAnswers(SUCCESS);
        long id = returning("UNKNOWN", "UNKNOWN");

        round();

        assertThat(state(id)).isEqualTo("FAILED DEPOSIT_REJECTED_RETURNED"
                + " | WITHDRAW 1 SUCCEEDED, DEPOSIT 1 REJECTED, RETURN 1 REJECTED, RETURN 2 SUCCEEDED");
        verifyCalls(1, 0, 1);
    }

    @Test
    void 계속_모름이면_여러_바퀴를_돌아도_이체를_보내지_않고_단계가_늘지_않는다() {
        inquiryAnswers(PROCESSING, NO_RESPONSE);
        long id = depositing("REQUESTED");

        for (int i = 0; i < 5; i++) {
            round();
        }

        assertThat(state(id)).isEqualTo("UNKNOWN null | WITHDRAW 1 SUCCEEDED, DEPOSIT 1 UNKNOWN");
        verifyCalls(5, 0, 0);
    }

    @Test
    void 점검이_이어지면_한_바퀴에_한_줄만_늘고_은행이_열리면_한_번만_더_보낸다() {
        depositAnswers(MAINTENANCE, MAINTENANCE, SUCCESS);
        long id = transfer("REQUESTED");
        step(id, "WITHDRAW", 1, "SUCCEEDED");
        step(id, "DEPOSIT", 1, "REJECTED");
        List<Map<String, Object>> oldSteps = steps();

        round();
        String waiting = "REQUESTED null | WITHDRAW 1 SUCCEEDED, DEPOSIT 1 REJECTED, DEPOSIT 2 REJECTED";
        assertThat(state(id)).isEqualTo(waiting);
        round();
        assertThat(state(id)).isEqualTo(waiting + ", DEPOSIT 3 REJECTED");
        round();
        round();

        assertThat(state(id)).isEqualTo(waiting.replace("REQUESTED null", "SUCCEEDED null")
                + ", DEPOSIT 3 REJECTED, DEPOSIT 4 SUCCEEDED");
        // P5: 앞 단계는 그대로이고 번호는 모두 다르다
        assertThat(steps().subList(0, 2)).isEqualTo(oldSteps);
        assertThat(steps()).extracting(step -> step.get("bank_dlng_id")).doesNotHaveDuplicates();
        verifyCalls(0, 3, 0);
    }

    @Test
    void 안_들어간_재반환은_송금에_저장된_계좌가_아니라_재반환_단계의_계좌로_다시_보낸다() {
        returnAnswers(SUCCESS);
        long id = returning("REQUESTED", "REJECTED");
        step(id, "RETURN", 2, "REJECTED", PRIMARY_FINTECH, Instant.now());

        round();

        assertThat(state(id)).startsWith("FAILED DEPOSIT_REJECTED_RETURNED").endsWith("RETURN 3 SUCCEEDED");
        verifyCalls(0, 0, 1);
        verify(openBankingClient).returnToSender(any(), any(), eq(id), eq(PRIMARY_FINTECH), eq(1000L), eq(7L), any(), isNull());
    }

    @Test
    void 두_대가_동시에_다시_보내도_새_단계_한_줄이고_은행은_한_번만_부른다() throws Exception {
        depositAnswers(MAINTENANCE);
        long id = transfer("REQUESTED");
        step(id, "WITHDRAW", 1, "SUCCEEDED");
        step(id, "DEPOSIT", 1, "REJECTED");
        TransferStep rejected = stepRepository.findResendable().getFirst();
        CyclicBarrier together = new CyclicBarrier(2);

        try (ExecutorService servers = Executors.newFixedThreadPool(2)) {
            List<Future<?>> calls = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                calls.add(servers.submit(() -> {
                    together.await(30, TimeUnit.SECONDS);
                    recoveryService.resend(rejected);
                    return null;
                }));
            }
            for (Future<?> call : calls) {
                call.get(30, TimeUnit.SECONDS);
            }
        }

        assertThat(state(id)).isEqualTo(
                "REQUESTED null | WITHDRAW 1 SUCCEEDED, DEPOSIT 1 REJECTED, DEPOSIT 2 REJECTED");
        verifyCalls(0, 1, 0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"UNKNOWN", "SUCCEEDED", "FAILED", "RETURN_HELD"})
    void 그_사이_송금_상태가_바뀌었으면_다시_보내지_않는다(String changed) {
        long id = returning("REQUESTED", "REJECTED");
        TransferStep rejected = stepRepository.findResendable().getFirst();
        jdbcClient.sql("UPDATE tb_rmt_t SET stts_cd = ?").param(changed).update();
        String before = state(id);

        recoveryService.resend(rejected);

        assertThat(state(id)).isEqualTo(before);
        verifyNoInteractions(openBankingClient);
    }

    @Test
    void 한_건이_예외로_끝나도_다음_건을_처리하고_예외_문장은_남기지_않는다(CapturedOutput output) {
        long broken = depositing("UNKNOWN");
        long next = depositing("UNKNOWN");
        when(openBankingClient.inquireResult(any(), any(), any(), anyLong()))
                .thenThrow(new IllegalStateException("가짜 예외 문장")).thenReturn(SUCCESS);

        round();

        assertThat(state(broken)).startsWith("UNKNOWN null");
        assertThat(state(next)).startsWith("SUCCEEDED null");
        assertThat(output.getAll())
                .containsPattern("ERROR .*TransferRecoveryScheduler .*transferId=" + broken + " IllegalStateException")
                .doesNotContain("가짜 예외 문장");
    }

    @Test
    void 시작한_지_8분이_되면_새_건을_시작하지_않고_다음_바퀴에_맡긴다() {
        long first = depositing("UNKNOWN");
        long second = depositing("UNKNOWN");
        long waiting = returning("REQUESTED", "REJECTED");
        AtomicReference<Instant> now = new AtomicReference<>(Instant.now());
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(call -> now.get());
        when(openBankingClient.inquireResult(any(), any(), any(), anyLong())).thenAnswer(call -> {
            now.updateAndGet(time -> time.plus(Duration.ofMinutes(8)));
            return SUCCESS;
        });
        returnAnswers(SUCCESS);

        scheduler.run(clock);

        assertThat(state(first)).startsWith("SUCCEEDED");
        assertThat(state(second)).startsWith("UNKNOWN");
        assertThat(state(waiting)).startsWith("REQUESTED");
        verifyCalls(1, 0, 0);

        round();

        assertThat(state(second)).startsWith("SUCCEEDED");
        assertThat(state(waiting)).startsWith("FAILED DEPOSIT_REJECTED_RETURNED");
    }

    @Test
    void 다른_서버가_돌고_있으면_돌지_않고_끝나면_돈다() {
        inquiryAnswers(SUCCESS);
        long id = depositing("UNKNOWN");
        jdbcClient.sql("DELETE FROM shedlock WHERE name = 'transfer-recovery'").update();
        jdbcClient.sql("""
                INSERT INTO shedlock (name, lock_until, locked_at, locked_by)
                VALUES ('transfer-recovery', UTC_TIMESTAMP(3) + INTERVAL 5 MINUTE, UTC_TIMESTAMP(3), 'other')""").update();

        scheduler.run();
        verifyNoInteractions(openBankingClient);

        jdbcClient.sql("DELETE FROM shedlock WHERE name = 'transfer-recovery'").update();
        // ShedLock은 만든 줄을 기억해 다시 만들지 않으므로, 끝난 잠금 줄로 되돌린다
        jdbcClient.sql("""
                INSERT INTO shedlock (name, lock_until, locked_at, locked_by)
                VALUES ('transfer-recovery', UTC_TIMESTAMP(3) - INTERVAL 1 SECOND, UTC_TIMESTAMP(3), 'other')""").update();
        scheduler.run();
        assertThat(state(id)).startsWith("SUCCEEDED");
    }

    @Test
    void 딱_30분은_알리지_않고_1밀리초라도_넘으면_알린다(CapturedOutput output) {
        inquiryAnswers(PROCESSING);
        Instant since = Instant.parse("2026-12-28T01:00:00.123Z");
        long id = transfer("UNKNOWN");
        step(id, "WITHDRAW", 1, "UNKNOWN", SENDER_FINTECH, since);

        runAt(since.plus(Duration.ofMinutes(30)));
        assertThat(alarms(output, id)).isZero();

        runAt(since.plus(Duration.ofMinutes(30)).plusMillis(1));
        assertThat(alarms(output, id)).isEqualTo(1);
        assertThat(output.getAll()).contains("contractId=1 WITHDRAW since=2026-12-28T01:00:00.123Z");
    }

    @Test
    void 다섯_바퀴를_돌아도_다시_보내_새_단계가_생겨도_알람은_한_번이다(CapturedOutput output) {
        inquiryAnswers(PROCESSING);
        depositAnswers(MAINTENANCE);
        Instant since = Instant.now().minus(Duration.ofMinutes(31));
        long unknown = transfer("UNKNOWN");
        step(unknown, "WITHDRAW", 1, "UNKNOWN", SENDER_FINTECH, since);
        long resending = transfer("REQUESTED");
        step(resending, "WITHDRAW", 1, "SUCCEEDED", SENDER_FINTECH, since);
        step(resending, "DEPOSIT", 1, "REJECTED", RECEIVER_FINTECH, since);

        for (int i = 0; i < 5; i++) {
            round();
        }

        assertThat(state(resending)).endsWith("DEPOSIT 6 REJECTED");
        assertThat(alarms(output, unknown)).isEqualTo(1);
        assertThat(alarms(output, resending)).isEqualTo(1);
    }

    @Test
    void 지금_단계_종류를_처음_보낸_때부터_센다(CapturedOutput output) {
        inquiryAnswers(PROCESSING);
        Instant now = Instant.now();
        long id = transfer("UNKNOWN");
        step(id, "WITHDRAW", 1, "SUCCEEDED", SENDER_FINTECH, now.minus(Duration.ofMinutes(50)));
        step(id, "DEPOSIT", 1, "UNKNOWN", RECEIVER_FINTECH, now.minus(Duration.ofMinutes(10)));

        runAt(now);

        assertThat(alarms(output, id)).isZero();
    }

    @Test
    void 재반환을_누르면_그때부터_30분을_새로_세고_다시_한_번_알린다(CapturedOutput output) {
        inquiryAnswers(NOT_FOUND, PROCESSING);
        returnAnswers(NO_RESPONSE);
        Instant retriedAt = Instant.now().minus(Duration.ofMinutes(20)).truncatedTo(ChronoUnit.MILLIS);
        long id = transfer("UNKNOWN");
        step(id, "WITHDRAW", 1, "SUCCEEDED", SENDER_FINTECH, retriedAt.minusSeconds(7200));
        step(id, "DEPOSIT", 1, "REJECTED", RECEIVER_FINTECH, retriedAt.minusSeconds(7200));
        step(id, "RETURN", 1, "REJECTED", SENDER_FINTECH, retriedAt.minusSeconds(7200));
        jdbcClient.sql("UPDATE tb_rmt_stp_d SET optr_noti_dt = dmnd_dt WHERE stp_type_cd = 'RETURN'").update();
        String retried = step(id, "RETURN", 2, "UNKNOWN", PRIMARY_FINTECH, retriedAt);
        jdbcClient.sql("UPDATE tb_rmt_stp_d SET frst_rgtr_id = 'OPTR:5' WHERE bank_dlng_id = ?").param(retried).update();

        runAt(retriedAt.plus(Duration.ofMinutes(30)));
        assertThat(state(id)).endsWith("RETURN 2 REJECTED, RETURN 3 UNKNOWN"); // 서비스가 다시 보낸 것은 새로 세지 않는다
        assertThat(alarms(output, id)).isZero();

        for (int i = 1; i <= 3; i++) {
            runAt(retriedAt.plus(Duration.ofMinutes(30)).plusMillis(i));
        }
        assertThat(alarms(output, id)).isEqualTo(1);
    }

    @Test
    void 두_대가_같은_단계를_알리려_하면_먼저_저장한_쪽만_알린다() {
        long id = depositing("UNKNOWN");
        long stepId = stepRepository.findFirstByTransferIdOrderByIdDesc(id).orElseThrow().getId();

        assertThat(resultService.markAlerted(stepId, Instant.now())).isTrue();
        assertThat(resultService.markAlerted(stepId, Instant.now())).isFalse();
    }

    private void runAt(Instant now) {
        scheduler.run(Clock.fixed(now, ZoneOffset.UTC));
    }

    private static long alarms(CapturedOutput output, long transferId) {
        return output.getAll().lines()
                .filter(line -> line.contains("ERROR") && line.contains("30분 넘게 확인 중 transferId=" + transferId + " "))
                .count();
    }

    /** 1분 작업 한 바퀴. */
    private void round() {
        scheduler.run(Clock.systemUTC());
    }

    private void confirmAll() {
        stepRepository.findUnconfirmed(Instant.now().minusSeconds(60)).forEach(recoveryService::confirm);
    }

    private void inquiryAnswers(TransferAnswer... answers) {
        when(openBankingClient.inquireResult(any(), any(), any(), anyLong())).thenAnswer(inOrder(answers));
    }

    private void depositAnswers(TransferAnswer... answers) {
        when(openBankingClient.deposit(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any()))
                .thenAnswer(inOrder(answers));
    }

    private void returnAnswers(TransferAnswer... answers) {
        when(openBankingClient.returnToSender(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any()))
                .thenAnswer(inOrder(answers));
    }

    /** 차례로 답하고, 다 쓰면 마지막 답을 되풀이한다. 부를 때 트랜잭션이 열려 있었는지도 센다. */
    private Answer<TransferAnswer> inOrder(TransferAnswer... answers) {
        AtomicInteger calls = new AtomicInteger();
        return call -> {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                bankCallsInTransaction.incrementAndGet();
            }
            return answers[Math.min(calls.getAndIncrement(), answers.length - 1)];
        };
    }

    /** 출금은 어디서도 다시 보내지 않으므로 늘 0번이다. */
    private void verifyCalls(int inquiries, int deposits, int returns) {
        verify(openBankingClient, times(inquiries)).inquireResult(any(), any(), any(), anyLong());
        verify(openBankingClient, times(deposits))
                .deposit(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any());
        verify(openBankingClient, times(returns))
                .returnToSender(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any());
        verifyNoMoreInteractions(openBankingClient);
    }

    /** 송금의 상태 · 실패 코드와 단계들의 종류 · 차례 · 상태. */
    private String state(long transferId) {
        return jdbcClient.sql("""
                SELECT CONCAT(t.stts_cd, ' ', IFNULL(t.fail_cd, 'null'), ' | ',
                              GROUP_CONCAT(s.stp_type_cd, ' ', s.stp_seq, ' ', s.stts_cd ORDER BY s.sn SEPARATOR ', '))
                  FROM tb_rmt_t t JOIN tb_rmt_stp_d s ON s.rmt_sn = t.sn WHERE t.sn = ? GROUP BY t.sn""")
                .param(transferId).query(String.class).single();
    }

    private List<Map<String, Object>> steps() {
        return jdbcClient.sql("SELECT * FROM tb_rmt_stp_d ORDER BY sn").query().listOfRows();
    }

    private long count(String table) {
        return jdbcClient.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single();
    }

    /** 출금은 끝났고 입금의 결과가 정해지지 않은 송금. */
    private long depositing(String depositStatus) {
        long id = transfer("UNKNOWN");
        step(id, "WITHDRAW", 1, "SUCCEEDED");
        step(id, "DEPOSIT", 1, depositStatus);
        return id;
    }

    private long returning(String transferStatus, String returnStatus) {
        long id = transfer(transferStatus);
        step(id, "WITHDRAW", 1, "SUCCEEDED");
        step(id, "DEPOSIT", 1, "REJECTED");
        step(id, "RETURN", 1, returnStatus);
        return id;
    }

    private long transfer(String status) {
        int no = ++serial;
        jdbcClient.sql("""
                INSERT INTO tb_rmt_t (dmnd_no, idem_key, ctrt_sn, doc_no, prps_cd, sndr_mbr_sn, addrse_mbr_sn, sndr_nm,
                                      addrse_nm, tkmny_fntc_utztn_no, dpst_fntc_utztn_no, amt, schdl_cn, stts_cd, dmnd_dt)
                VALUES (:no, :no, :contractId, 'L-TEST', 'DISBURSE', 7, 8, :sender, :receiver, :senderFintech,
                        :receiverFintech, 1000, '[{"label":"1","dueDate":"2027-01-31","amount":1000}]', :status, UTC_TIMESTAMP(3))""")
                .param("no", "T-" + no).param("contractId", no).param("sender", SENDER_NAME)
                .param("receiver", RECEIVER_NAME).param("senderFintech", SENDER_FINTECH)
                .param("receiverFintech", RECEIVER_FINTECH).param("status", status).update();
        return jdbcClient.sql("SELECT sn FROM tb_rmt_t WHERE ctrt_sn = ?").param(no).query(Long.class).single();
    }

    /** 2분 전에 요청한 단계. */
    private void step(long transferId, String type, int seq, String status) {
        step(transferId, type, seq, status, type.equals("DEPOSIT") ? RECEIVER_FINTECH : SENDER_FINTECH,
                Instant.now().minusSeconds(120));
    }

    private String step(long transferId, String type, int seq, String status, String fintechUseNum, Instant requestedAt) {
        String bankTranId = "M202612345U9%08d".formatted(++serial);
        String requested = requestedAt.truncatedTo(ChronoUnit.MILLIS).toString().replace('T', ' ').replace("Z", "");
        jdbcClient.sql("""
                INSERT INTO tb_rmt_stp_d (rmt_sn, stp_type_cd, stp_seq, bank_dlng_id, fntc_utztn_no, amt, stts_cd, dmnd_dt, cmptn_dt)
                VALUES (:id, :type, :seq, :bankTranId, :fintech, 1000, :status, :requested,
                        IF(:status = 'SUCCEEDED', :requested, NULL))""")
                .param("id", transferId).param("type", type).param("seq", seq).param("bankTranId", bankTranId)
                .param("fintech", fintechUseNum).param("status", status).param("requested", requested).update();
        return bankTranId;
    }

    private static TransferAnswer received(String rspCode, String bankRspCode) {
        return new TransferAnswer(TransferDelivery.RECEIVED, rspCode, bankRspCode, "20261230103001456");
    }
}
