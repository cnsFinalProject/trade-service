package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.event.EventPublisher;
import com.br.common.event.OutboxRelay;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferDelivery;
import com.br.trade.dto.openbanking.TransferOutcome;
import com.br.trade.dto.openbanking.TransferResult;
import com.br.trade.dto.transfer.TransferFault;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepType;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferStepRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

/** 갚기 송금의 결과가 회차 · EVT-08 · 알림 신호로 이어지는지 본다. 은행만 가짜다. dev: 장애 시연 빈이 있는 프로필이다. */
@SpringBootTest
@ActiveProfiles("dev")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class RepaymentResultTest {

    private static final long LENDER = 1L;
    private static final long BORROWER = 2L;
    private static final String LENDER_NAME = "가짜빌려줌";
    private static final String BORROWER_NAME = "가짜빌림";
    private static final String LENDER_FINTECH = "120202699999999999999901";
    private static final String BORROWER_FINTECH = "120202699999999999999902";
    private static final Instant WITHDRAWN_AT = Instant.parse("2027-01-31T05:00:01.456Z");
    private static final Instant DEPOSITED_AT = Instant.parse("2027-01-31T05:00:02.789Z");
    private static final JsonMapper JSON = new JsonMapper();
    private static final TransferAnswer SUCCESS = received("A0000", "000");
    private static final TransferAnswer NOT_SENT = TransferAnswer.without(TransferDelivery.NOT_SENT);

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    TransferResultService resultService;
    @Autowired
    TransferSendService sendService;
    @Autowired
    TransferRecoveryScheduler scheduler;
    @Autowired
    TransferFaultService faultService;
    @Autowired
    TransferRepository transferRepository;
    @Autowired
    TransferStepRepository stepRepository;
    @Autowired
    BankTranIdGenerator bankTranIdGenerator;
    @Autowired
    TransactionTemplate transactionTemplate;
    @Autowired
    JdbcClient jdbcClient;
    @MockitoSpyBean
    EventPublisher eventPublisher;
    @MockitoBean
    OpenBankingClient openBankingClient;
    /** 가짜 이벤트가 로컬 Compose의 Kafka로 나가지 않게 막는다. */
    @MockitoBean
    OutboxRelay outboxRelay;

    /** 은행에 보낸 단계 · 계좌 주인 · 붙은 장애. */
    private final List<String> sent = new ArrayList<>();
    private int serial;

    @BeforeEach
    void setUp() {
        for (String table : List.of("tb_rmt_stp_d", "tb_rmt_t", "tb_rpmt_inst_d", "tb_otbx_evt_t")) {
            jdbcClient.sql("DELETE FROM " + table).update();
        }
    }

    @AfterEach
    void 로그에_이름과_핀테크이용번호가_없다(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(LENDER_NAME, BORROWER_NAME, LENDER_FINTECH, BORROWER_FINTECH);
    }

    // 성공

    @ParameterizedTest
    @ValueSource(strings = {"SCHEDULED", "OVERDUE"})
    void 입금이_성공하면_회차를_갚음으로_바꾸고_영수증_이벤트와_알림을_하나씩_보낸다(String before) {
        installment(10, 1, 1, "1", 1000, 0, "PAID");
        installment(10, 1, 2, "2", 2000, 0, "SUPERSEDED");
        long target = installment(10, 2, 1, "2-1", 900, 100, before);
        installment(10, 2, 2, "2-2", 500, 0, "SCHEDULED");
        installment(10, 2, 3, "2-3", 300, 0, "OVERDUE");
        installment(11, 1, 1, "1", 700, 0, before);
        TransferStep withdraw = repay(target);
        TransferStep deposit = resultService.record(withdraw, succeeded(WITHDRAWN_AT)).orElseThrow();
        assertThat(events()).isEmpty();

        assertThat(resultService.record(deposit, succeeded(DEPOSITED_AT))).isEmpty();

        assertThat(transfer(deposit)).isEqualTo("SUCCEEDED null 2027-01-31 05:00:02.789");
        assertThat(installments()).containsExactly(
                "10 1 PAID 1000+0", "10 2 SUPERSEDED 0+0", "10 2-1 PAID 900+100", "10 2-2 SCHEDULED 0+0",
                "10 2-3 OVERDUE 0+0", "11 1 " + before + " 0+0");
        assertThat(events()).extracting(Event::topicAndKey).containsExactly("repayment-recorded 10", "signal 10");
        assertJson(events().get(0), """
                {"contractId": 10, "contractNo": "L-TEST", "installmentId": %d, "label": "2-1", "dueDate": "2027-01-31",
                 "amount": 1000, "remainingAfter": 800, "remainingInstallments": 2, "paidAt": "2027-01-31T05:00:02.789Z",
                 "transferId": %d, "transferNo": "R-TEST-1", "withdrawTranId": "%s", "depositTranId": "%s"}
                """.formatted(target, deposit.getTransferId(), withdraw.getBankTranId(), deposit.getBankTranId()));
        assertSignal(events().get(1), "REPAID", "2, 1", deposit.getTransferId());
    }

    @Test
    void 마지막_회차면_영수증_이벤트만_보내고_REPAID는_보내지_않는다() {
        installment(10, 1, 1, "1", 1000, 0, "PAID");
        installment(10, 1, 2, "2", 1000, 0, "SUPERSEDED");
        TransferStep deposit = depositStep(installment(10, 2, 1, "3", 1000, 0, "SCHEDULED"));

        resultService.record(deposit, succeeded(DEPOSITED_AT));

        assertThat(installments()).contains("10 3 PAID 1000+0");
        assertThat(events()).singleElement().satisfies(event -> {
            assertThat(event.topicAndKey()).isEqualTo("repayment-recorded 10");
            assertThat(event.body()).contains("\"remainingAfter\":0,", "\"remainingInstallments\":0,");
        });
    }

    @Test
    void 출금이_늦게_확정되고_입금을_다시_보내도_성공한_단계의_거래번호를_보낸다() {
        TransferStep withdraw = repay(oneOfTwo());
        resultService.record(withdraw, new TransferResult(TransferOutcome.UNKNOWN, null));
        TransferStep rejected = resultService.record(withdraw, succeeded(WITHDRAWN_AT)).orElseThrow();
        resultService.record(rejected, new TransferResult(TransferOutcome.NOT_RECEIVED, null));
        TransferStep resent = resultService.acceptResend(rejected).orElseThrow();

        resultService.record(resent, succeeded(DEPOSITED_AT));

        assertThat(resent.getBankTranId()).isNotEqualTo(rejected.getBankTranId());
        assertThat(events()).hasSize(2);
        assertThat(events().getFirst().body())
                .contains("\"withdrawTranId\":\"" + withdraw.getBankTranId() + "\"",
                        "\"depositTranId\":\"" + resent.getBankTranId() + "\"")
                .doesNotContain(rejected.getBankTranId());
    }

    // 실패

    @ParameterizedTest(name = "{0} {1} → {2}")
    @CsvSource(nullValues = "null", value = {
            "REJECTED, 422, INSUFFICIENT_BALANCE", "REJECTED, 423, ACCOUNT_SUSPENDED",
            "REJECTED, 429, DAILY_LIMIT_EXCEEDED", "MAINTENANCE, null, BANK_MAINTENANCE", "NOT_RECEIVED, null, null"})
    void 출금이_안_되면_REPAY_FAILED만_보내고_회차는_그대로다(TransferOutcome outcome, String bankRspCode, String failureCode) {
        TransferStep withdraw = repay(oneOfTwo());

        assertThat(resultService.record(withdraw, new TransferResult(outcome, null, bankRspCode))).isEmpty();

        assertThat(transfer(withdraw)).isEqualTo("FAILED " + failureCode + " null");
        assertThat(installments()).containsExactly("10 1 OVERDUE 0+0", "10 2 SCHEDULED 0+0");
        assertThat(events()).hasSize(1);
        assertSignal(events().getFirst(), "REPAY_FAILED", "2", withdraw.getTransferId());
    }

    @Test
    void 입금이_거절돼_돌려주면_REPAY_RETURNED만_보내고_같은_회차를_다시_갚을_수_있다() {
        long installmentId = oneOfTwo();
        TransferStep returned = returnStep(installmentId);
        assertThat(events()).isEmpty();

        resultService.record(returned, succeeded(DEPOSITED_AT));

        assertThat(transfer(returned)).isEqualTo("FAILED DEPOSIT_REJECTED_RETURNED null");
        assertThat(installments()).containsExactly("10 1 OVERDUE 0+0", "10 2 SCHEDULED 0+0");
        assertThat(events()).hasSize(1);
        assertSignal(events().getFirst(), "REPAY_RETURNED", "2", returned.getTransferId());

        TransferStep again = depositStep(installmentId);
        resultService.record(again, succeeded(DEPOSITED_AT));

        assertThat(again.getTransferId()).isNotEqualTo(returned.getTransferId());
        assertThat(transfer(again)).startsWith("SUCCEEDED null");
        assertThat(installments()).containsExactly("10 1 PAID 1000+0", "10 2 SCHEDULED 0+0");
        assertThat(events()).extracting(Event::topicAndKey)
                .containsExactly("signal 10", "repayment-recorded 10", "signal 10");
        assertSignal(events().getLast(), "REPAID", "2, 1", again.getTransferId());
    }

    @ParameterizedTest
    @CsvSource({"WITHDRAW, UNKNOWN", "DEPOSIT, UNKNOWN", "DEPOSIT, MAINTENANCE", "DEPOSIT, NOT_RECEIVED",
            "RETURN, UNKNOWN", "RETURN, MAINTENANCE", "RETURN, NOT_RECEIVED", "RETURN, REJECTED"})
    void 결과가_정해지지_않았으면_아무것도_보내지_않는다(TransferStepType type, TransferOutcome outcome) {
        long installmentId = oneOfTwo();
        TransferStep step = switch (type) {
            case WITHDRAW -> repay(installmentId);
            case DEPOSIT -> depositStep(installmentId);
            case RETURN -> returnStep(installmentId);
        };

        assertThat(resultService.record(step, new TransferResult(outcome, null))).isEmpty();

        assertThat(events()).isEmpty();
        assertThat(installments()).containsExactly("10 1 OVERDUE 0+0", "10 2 SCHEDULED 0+0");
    }

    @Test
    void 반환_보류에서_운영자가_다시_반환해_성공하면_REPAY_RETURNED를_하나_보낸다() {
        TransferStep held = returnStep(oneOfTwo());
        resultService.record(held, rejected());
        assertThat(transfer(held)).startsWith("RETURN_HELD");

        TransferStep retried = resultService.acceptReturnRetry(held.getTransferId(), BORROWER_FINTECH);
        resultService.record(retried, succeeded(DEPOSITED_AT));

        assertThat(transfer(held)).isEqualTo("FAILED DEPOSIT_REJECTED_RETURNED null");
        assertThat(events()).hasSize(1);
        assertSignal(events().getFirst(), "REPAY_RETURNED", "2", held.getTransferId());
    }

    // 한 번만

    @Test
    void 확정된_입금에_결과가_또_와도_회차와_이벤트가_그대로다() {
        TransferStep deposit = depositStep(oneOfTwo());
        resultService.record(deposit, succeeded(DEPOSITED_AT));
        List<String> installments = installments();
        List<Event> events = events();

        for (TransferOutcome outcome : TransferOutcome.values()) {
            assertThat(resultService.record(deposit, new TransferResult(outcome,
                    outcome == TransferOutcome.SUCCEEDED ? DEPOSITED_AT.plusSeconds(60) : null))).isEmpty();
        }

        assertThat(transfer(deposit)).isEqualTo("SUCCEEDED null 2027-01-31 05:00:02.789");
        assertThat(installments()).isEqualTo(installments);
        assertThat(events()).isEqualTo(events).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PAID", "SUPERSEDED"})
    void 회차를_갚음으로_못_바꾸면_송금과_단계까지_되돌려진다(String forced) {
        long installmentId = oneOfTwo();
        TransferStep deposit = depositStep(installmentId);
        // 갚는 중인 회차는 DB가 대체를 막으므로 외래 키 검사를 잠깐 끄고 만든다
        transactionTemplate.executeWithoutResult(tx -> {
            jdbcClient.sql("SET FOREIGN_KEY_CHECKS = 0").update();
            jdbcClient.sql("UPDATE tb_rpmt_inst_d SET stts_cd = ?, pay_prn_amt = ? WHERE sn = ?")
                    .params(forced, forced.equals("PAID") ? 1000 : 0, installmentId).update();
            jdbcClient.sql("SET FOREIGN_KEY_CHECKS = 1").update();
        });
        List<String> installments = installments();

        assertThatThrownBy(() -> resultService.record(deposit, succeeded(DEPOSITED_AT)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getDetails()).containsEntry("status", forced));

        assertNotFinished(deposit);
        assertThat(installments()).isEqualTo(installments);
    }

    @Test
    void 성공한_출금이_없으면_모두_되돌려진다() {
        TransferStep deposit = depositStep(oneOfTwo());
        jdbcClient.sql("UPDATE tb_rmt_stp_d SET stts_cd = 'UNKNOWN', cmptn_dt = NULL WHERE stp_type_cd = 'WITHDRAW'").update();

        assertThatThrownBy(() -> resultService.record(deposit, succeeded(DEPOSITED_AT)))
                .isInstanceOf(IllegalStateException.class);

        assertNotFinished(deposit);
        assertThat(installments()).containsExactly("10 1 OVERDUE 0+0", "10 2 SCHEDULED 0+0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"repayment-recorded", "signal"})
    void 이벤트를_저장하지_못하면_모두_되돌려지고_다시_하면_한_번만_처리된다(String topic) {
        TransferStep deposit = depositStep(oneOfTwo());
        EventPublisher target = AopTestUtils.getTargetObject(eventPublisher);
        // 아웃박스에 넣은 뒤에 실패시켜, 들어간 줄도 사라지는지 본다
        doAnswer(call -> {
            call.callRealMethod();
            throw new IllegalStateException("가짜 실패");
        }).when(target).publish(eq(topic), any(), any());

        assertThatThrownBy(() -> resultService.record(deposit, succeeded(DEPOSITED_AT))).hasMessage("가짜 실패");

        assertNotFinished(deposit);
        assertThat(installments()).containsExactly("10 1 OVERDUE 0+0", "10 2 SCHEDULED 0+0");

        doCallRealMethod().when(target).publish(eq(topic), any(), any());
        resultService.record(deposit, succeeded(DEPOSITED_AT));
        resultService.record(deposit, succeeded(DEPOSITED_AT));

        assertRepaid(deposit);
    }

    // 이어 가기

    @Test
    void 새로_보내면_출금은_빌린_사람_입금은_빌려준_사람_계좌에_한_번씩_나간다() {
        bankAnswers(SUCCESS, SUCCESS);
        TransferStep withdraw = repay(oneOfTwo());

        sendService.sendNew(withdraw, BORROWER);

        assertThat(sent).containsExactly("WITHDRAW 빌린 사람 null", "DEPOSIT 빌려준 사람 null");
        assertRepaid(withdraw);
    }

    @Test
    void 한_분_작업이_출금을_확정하고_안_들어간_입금을_다시_보내도_같은_결과다() {
        bankAnswers(null, NOT_SENT, SUCCESS);
        when(openBankingClient.inquireResult(any(), any(), any(), anyLong())).thenReturn(SUCCESS);
        TransferStep withdraw = repay(oneOfTwo());

        scheduler.run(Clock.systemUTC());
        scheduler.run(Clock.systemUTC());

        assertThat(sent).containsExactly("DEPOSIT 빌려준 사람 null", "DEPOSIT 빌려준 사람 null");
        assertRepaid(withdraw);
    }

    @ParameterizedTest
    @EnumSource(value = TransferStepType.class, names = {"WITHDRAW", "DEPOSIT"})
    void 빌린_사람이_켜_둔_장애는_고른_단계에만_한_번_붙는다(TransferStepType step) {
        bankAnswers(SUCCESS, SUCCESS);
        long first = oneOfTwo();
        long second = installment(10, 1, 3, "3", 1000, 0, "SCHEDULED");
        faultService.start(BORROWER, step, TransferFault.LATE);

        sendService.sendNew(repay(first), BORROWER);
        sendService.sendNew(repay(second), BORROWER);

        boolean onWithdraw = step == TransferStepType.WITHDRAW;
        assertThat(sent).containsExactly(
                "WITHDRAW 빌린 사람 " + (onWithdraw ? "LATE" : "null"), "DEPOSIT 빌려준 사람 " + (onWithdraw ? "null" : "LATE"),
                "WITHDRAW 빌린 사람 null", "DEPOSIT 빌려준 사람 null");
    }

    private void assertRepaid(TransferStep step) {
        assertThat(transfer(step)).startsWith("SUCCEEDED null");
        assertThat(installments()).containsExactly("10 1 PAID 1000+0", "10 2 SCHEDULED 0+0");
        assertThat(events()).extracting(Event::topicAndKey).containsExactly("repayment-recorded 10", "signal 10");
    }

    private void assertNotFinished(TransferStep deposit) {
        assertThat(transfer(deposit)).isEqualTo("REQUESTED null null");
        assertThat(stepRepository.findById(deposit.getId()).orElseThrow().getStatus()).hasToString("REQUESTED");
        assertThat(events()).isEmpty();
    }

    private static void assertSignal(Event event, String type, String targets, long transferId) {
        assertThat(event.topicAndKey()).isEqualTo("signal 10");
        assertJson(event, """
                {"type": "%s", "contractId": 10, "version": null, "targetUserIds": [%s], "lenderUserId": null,
                 "borrowerUserId": null, "inPerson": null, "actorNameMasked": null, "transferId": %d, "senderUserId": 2,
                 "installmentId": null, "label": null, "dueDate": null, "amount": null}
                """.formatted(type, targets, transferId));
    }

    private static void assertJson(Event event, String expected) {
        // 칸 이름 · 값 · null 칸 · 받을 사람의 순서까지 모두 같아야 한다
        assertThat(JSON.readTree(event.body())).isEqualTo(JSON.readTree(expected));
    }

    /** 갚을 회차(연체 1000원)와 남을 회차가 있는 계약. 갚을 회차를 준다. */
    private long oneOfTwo() {
        long id = installment(10, 1, 1, "1", 1000, 0, "OVERDUE");
        installment(10, 1, 2, "2", 500, 0, "SCHEDULED");
        return id;
    }

    private long installment(long contractId, int version, int no, String label, long principal, long interest,
                             String status) {
        boolean paid = status.equals("PAID");
        jdbcClient.sql("""
                INSERT INTO tb_rpmt_inst_d (ctrt_sn, ctrt_ver_no, doc_no, inst_no, inst_indct_nm, dudt_ymd,
                                            prn_clm_amt, int_clm_amt, pay_prn_amt, pay_int_amt, stts_cd)
                VALUES (?, ?, 'L-TEST', ?, ?, '2027-01-31', ?, ?, ?, ?, ?)""")
                .params(contractId, version, no, label, principal, interest, paid ? principal : 0, paid ? interest : 0,
                        status).update();
        return jdbcClient.sql("SELECT MAX(sn) FROM tb_rpmt_inst_d").query(Long.class).single();
    }

    /** 2분 전에 접수한 갚기의 출금 단계. 접수 API(API-TR-04)가 아직 없어 바로 저장한다. */
    private TransferStep repay(long installmentId) {
        serial++;
        long amount = jdbcClient.sql("SELECT clm_amt FROM tb_rpmt_inst_d WHERE sn = ?").param(installmentId)
                .query(Long.class).single();
        Instant requestedAt = Instant.now().minusSeconds(120).truncatedTo(ChronoUnit.MILLIS);
        Transfer transfer = transferRepository.save(Transfer.builder()
                .requestNo("R-TEST-" + serial).idemKey("00000000-0000-0000-0000-%012d".formatted(serial))
                .contractId(10L).contractNo("L-TEST").kind(TransferKind.REPAY).installmentId(installmentId)
                .senderId(BORROWER).receiverId(LENDER).senderName(BORROWER_NAME).receiverName(LENDER_NAME)
                .senderFintechUseNum(BORROWER_FINTECH).receiverFintechUseNum(LENDER_FINTECH)
                .amount(amount).requestedAt(requestedAt).build());
        return stepRepository.save(TransferStep.builder()
                .transferId(transfer.getId()).type(TransferStepType.WITHDRAW).seq(1)
                .bankTranId(bankTranIdGenerator.next()).fintechUseNum(BORROWER_FINTECH)
                .amount(amount).requestedAt(requestedAt).build());
    }

    private TransferStep depositStep(long installmentId) {
        return resultService.record(repay(installmentId), succeeded(WITHDRAWN_AT)).orElseThrow();
    }

    private TransferStep returnStep(long installmentId) {
        return resultService.record(depositStep(installmentId), rejected()).orElseThrow();
    }

    private void bankAnswers(TransferAnswer withdraw, TransferAnswer... deposits) {
        when(openBankingClient.withdraw(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any(), any()))
                .thenAnswer(bank("WITHDRAW", withdraw));
        when(openBankingClient.deposit(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any()))
                .thenAnswer(bank("DEPOSIT", deposits));
    }

    /** 차례로 답하고, 다 쓰면 마지막 답을 되풀이한다. */
    private Answer<TransferAnswer> bank(String type, TransferAnswer... answers) {
        List<TransferAnswer> left = new ArrayList<>(Arrays.asList(answers));
        return call -> {
            // 여기서 던지면 TransferSendService가 삼키므로, 다른 계좌는 이름을 다르게 적어 sent 비교에서 걸리게 한다
            String owner = switch (call.getArgument(3, String.class)) {
                case BORROWER_FINTECH -> "빌린 사람";
                case LENDER_FINTECH -> "빌려준 사람";
                default -> "모르는 계좌";
            };
            sent.add(type + " " + owner + " " + call.getArgument(call.getArguments().length - 1));
            return left.size() > 1 ? left.removeFirst() : left.getFirst();
        };
    }

    private static TransferResult succeeded(Instant completedAt) {
        return new TransferResult(TransferOutcome.SUCCEEDED, completedAt);
    }

    private static TransferResult rejected() {
        return new TransferResult(TransferOutcome.REJECTED, null, "423");
    }

    private static TransferAnswer received(String rspCode, String bankRspCode) {
        return new TransferAnswer(TransferDelivery.RECEIVED, rspCode, bankRspCode, "20270131140001456");
    }

    /** 단계가 속한 송금의 상태 · 실패 이유 · 완료 시각. */
    private String transfer(TransferStep step) {
        return jdbcClient.sql("""
                SELECT CONCAT(stts_cd, ' ', IFNULL(fail_cd, 'null'), ' ', IFNULL(cmptn_dt, 'null'))
                  FROM tb_rmt_t WHERE sn = ?""").param(step.getTransferId()).query(String.class).single();
    }

    /** 회차마다 계약 · 이름 · 상태 · 갚은 원금 + 이자. */
    private List<String> installments() {
        return jdbcClient.sql("""
                SELECT CONCAT(ctrt_sn, ' ', inst_indct_nm, ' ', stts_cd, ' ', pay_prn_amt, '+', pay_int_amt)
                  FROM tb_rpmt_inst_d ORDER BY sn""").query(String.class).list();
    }

    private List<Event> events() {
        return jdbcClient.sql("""
                SELECT CONCAT(evt_type_cd, ' ', aggr_sn) AS topic_and_key, telgm_cn AS body
                  FROM tb_otbx_evt_t ORDER BY sn""").query(Event.class).list();
    }

    record Event(String topicAndKey, String body) {
    }
}
