package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.br.common.error.BusinessException;
import com.br.common.event.EventPublisher;
import com.br.common.event.ProcessedEvents;
import com.br.trade.config.OpenBankingProperties;
import com.br.trade.dto.openbanking.TransferOutcome;
import com.br.trade.dto.openbanking.TransferResult;
import com.br.trade.dto.transfer.ScheduleItem;
import com.br.trade.dto.transfer.TransferDisburseRequest;
import com.br.trade.dto.transfer.TransferDisburseRequest.Party;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepStatus;
import com.br.trade.entity.TransferStepType;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferStepRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

// NOT_SUPPORTED: 테스트 트랜잭션 없이 서비스가 진짜로 커밋 · 롤백한 결과를 본다
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@EnableConfigurationProperties(OpenBankingProperties.class)
@Import({TransferService.class, TransferResultService.class, BankTranIdGenerator.class, EventPublisher.class,
        ProcessedEvents.class})
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
@Testcontainers
class TransferResultServiceTest {

    private static final String SENDER_NAME = "가짜보냄";
    private static final String RECEIVER_NAME = "가짜받음";
    private static final String SENDER_FINTECH = "120202699999999999999901";
    private static final String RECEIVER_FINTECH = "120202699999999999999902";
    private static final LocalDate DUE_DATE = LocalDate.of(2027, 1, 31);
    private static final Instant WITHDRAWN_AT = Instant.parse("2026-12-28T15:30:01.456Z");
    private static final Instant DEPOSITED_AT = Instant.parse("2026-12-28T15:30:02.789Z");
    private static final Instant RETURNED_AT = Instant.parse("2026-12-28T15:30:03.123Z");

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    TransferService transferService;
    @Autowired
    TransferResultService resultService;
    @Autowired
    TransferRepository transferRepository;
    @Autowired
    TransferStepRepository stepRepository;
    @Autowired
    InstallmentRepository installmentRepository;
    @Autowired
    TransactionTemplate transactionTemplate;
    @Autowired
    JdbcClient jdbcClient;
    @MockitoSpyBean
    EventPublisher eventPublisher;

    @BeforeEach
    void setUp() {
        installmentRepository.deleteAllInBatch();
        stepRepository.deleteAllInBatch();
        transferRepository.deleteAllInBatch();
        jdbcClient.sql("DELETE FROM tb_otbx_evt_t").update();
    }

    @AfterEach
    void 로그에_이름과_핀테크이용번호가_없다(CapturedOutput output) {
        assertThat(output.getAll())
                .doesNotContain(SENDER_NAME, RECEIVER_NAME, SENDER_FINTECH, RECEIVER_FINTECH);
    }

    @Test
    void 출금이_성공하면_받는_사람에게_보낼_입금_단계를_저장하고_돌려준다() {
        TransferStep withdraw = accept();

        TransferStep deposit = resultService.record(withdraw, succeeded(WITHDRAWN_AT)).orElseThrow();

        assertStep(withdraw, TransferStepStatus.SUCCEEDED, WITHDRAWN_AT);
        assertTransfer(TransferStatus.REQUESTED, null, null);
        TransferStep saved = stepRepository.findById(deposit.getId()).orElseThrow();
        assertThat(saved.getTransferId()).isEqualTo(withdraw.getTransferId());
        assertThat(saved.getType()).isEqualTo(TransferStepType.DEPOSIT);
        assertThat(saved.getSeq()).isEqualTo(1);
        assertThat(saved.getStatus()).isEqualTo(TransferStepStatus.REQUESTED);
        assertThat(saved.getFintechUseNum()).isEqualTo(RECEIVER_FINTECH);
        assertThat(saved.getAmount()).isEqualTo(1000);
        assertThat(saved.getBankTranId()).hasSize(20).isNotEqualTo(withdraw.getBankTranId());
        // 은행과 결과조회에 그대로 넘기는 값이라 돌려준 값과 저장된 값이 같아야 한다
        assertThat(saved.getBankTranId()).isEqualTo(deposit.getBankTranId());
        assertThat(saved.getRequestedAt()).isEqualTo(deposit.getRequestedAt());
        assertNothingAnnounced();
    }

    @Test
    void 입금이_성공하면_송금을_끝내고_회차를_순서대로_만들고_성공을_알린다() {
        // 1-1과 11은 DB 글자 비교 규칙에서도 다른 회차여야 한다
        TransferStep deposit = depositStep(
                new ScheduleItem("1-1", DUE_DATE, 1L),
                new ScheduleItem("11", DUE_DATE.plusDays(1), 299L),
                new ScheduleItem("2", DUE_DATE.plusMonths(1), 700L));

        assertThat(resultService.record(deposit, succeeded(DEPOSITED_AT))).isEmpty();

        assertStep(deposit, TransferStepStatus.SUCCEEDED, DEPOSITED_AT);
        assertTransfer(TransferStatus.SUCCEEDED, null, DEPOSITED_AT);
        assertThat(installments()).containsExactly(
                "10 v1 L-10 1 1-1 2027-01-31 1+0=1 SCHEDULED",
                "10 v1 L-10 2 11 2027-02-01 299+0=299 SCHEDULED",
                "10 v1 L-10 3 2 2027-02-28 700+0=700 SCHEDULED");
        assertThat(events()).containsExactly("transfer-result 10 {\"requestNo\":\"T-1\",\"transferId\":"
                + deposit.getTransferId() + ",\"contractId\":10,\"result\":\"SUCCEEDED\",\"failureCode\":null,"
                + "\"depositedAt\":\"2026-12-28T15:30:02.789Z\"}");
    }

    @ParameterizedTest(name = "{0} {1} → {2}")
    @CsvSource(nullValues = "null", value = {
            "REJECTED, 422, INSUFFICIENT_BALANCE",
            "REJECTED, 429, DAILY_LIMIT_EXCEEDED",
            "REJECTED, 423, ACCOUNT_SUSPENDED",
            "REJECTED, 410, ACCOUNT_CLOSED",
            "REJECTED, 404, null",
            "MAINTENANCE, null, BANK_MAINTENANCE",
            "NOT_RECEIVED, null, null"})
    void 출금이_안_됐으면_송금을_실패로_끝내고_이유와_함께_알린다(
            TransferOutcome outcome, String bankRspCode, TransferFailureCode failureCode) {
        TransferStep withdraw = accept();

        assertThat(resultService.record(withdraw, new TransferResult(outcome, null, bankRspCode))).isEmpty();

        assertStep(withdraw, TransferStepStatus.REJECTED, null);
        assertTransfer(TransferStatus.FAILED, failureCode, null);
        assertThat(stepRepository.count()).isEqualTo(1);
        assertThat(installments()).isEmpty();
        assertThat(events()).containsExactly("transfer-result 10 {\"requestNo\":\"T-1\",\"transferId\":"
                + withdraw.getTransferId() + ",\"contractId\":10,\"result\":\"FAILED\",\"failureCode\":"
                + (failureCode == null ? "null" : "\"" + failureCode + "\"") + ",\"depositedAt\":null}");
    }

    @Test
    void 출금_결과를_모르면_송금도_모름이고_알리지_않고_나중에_성공이_오면_입금으로_이어진다() {
        TransferStep withdraw = accept();

        assertThat(resultService.record(withdraw, new TransferResult(TransferOutcome.UNKNOWN, null))).isEmpty();

        assertStep(withdraw, TransferStepStatus.UNKNOWN, null);
        assertTransfer(TransferStatus.UNKNOWN, null, null);
        assertThat(stepRepository.count()).isEqualTo(1);
        assertNothingAnnounced();

        assertThat(resultService.record(withdraw, succeeded(WITHDRAWN_AT))).isPresent();
        assertTransfer(TransferStatus.REQUESTED, null, null);
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource(nullValues = "null", value = {
            "MAINTENANCE, null, REJECTED, REQUESTED",
            "NOT_RECEIVED, null, REJECTED, REQUESTED",
            "UNKNOWN, null, UNKNOWN, UNKNOWN"})
    void 입금이_안_들어갔거나_모르면_반환과_회차를_만들지_않고_알리지_않는다(TransferOutcome outcome, String bankRspCode,
                                                    TransferStepStatus step, TransferStatus status) {
        TransferStep deposit = depositStep();

        assertThat(resultService.record(deposit, new TransferResult(outcome, null, bankRspCode))).isEmpty();

        assertStep(deposit, step, null);
        assertTransfer(status, null, null);
        assertThat(stepRepository.count()).isEqualTo(2);
        assertNothingAnnounced();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void 입금이_거절되면_보낸_사람에게_보낼_반환_단계를_저장하고_돌려준다(boolean unknownFirst, CapturedOutput output) {
        TransferStep deposit = depositStep();
        if (unknownFirst) {
            resultService.record(deposit, new TransferResult(TransferOutcome.UNKNOWN, null));
        }

        TransferStep returned = resultService.record(deposit, rejected("423")).orElseThrow();

        assertStep(deposit, TransferStepStatus.REJECTED, null);
        assertTransfer(TransferStatus.REQUESTED, null, null);
        assertThat(stepRepository.count()).isEqualTo(3);
        TransferStep saved = stepRepository.findById(returned.getId()).orElseThrow();
        assertThat(saved.getTransferId()).isEqualTo(deposit.getTransferId());
        assertThat(saved.getType()).isEqualTo(TransferStepType.RETURN);
        assertThat(saved.getSeq()).isEqualTo(1);
        assertThat(saved.getStatus()).isEqualTo(TransferStepStatus.REQUESTED);
        assertThat(saved.getFintechUseNum()).isEqualTo(SENDER_FINTECH);
        assertThat(saved.getAmount()).isEqualTo(1000);
        assertThat(saved.getBankTranId()).hasSize(20).isNotEqualTo(deposit.getBankTranId());
        // 은행과 결과조회에 그대로 넘기는 값이라 돌려준 값과 저장된 값이 같아야 한다
        assertThat(saved.getBankTranId()).isEqualTo(returned.getBankTranId());
        assertThat(saved.getRequestedAt()).isEqualTo(returned.getRequestedAt());
        assertNothingAnnounced();
        assertThat(output.getAll())
                .containsPattern("WARN .*TransferResultService .*transferId=" + deposit.getTransferId() + " .*423")
                .doesNotContainPattern("ERROR .*TransferResultService");
    }

    @Test
    void 반환_줄을_저장하지_못하면_입금_거절도_되돌려진다() {
        TransferStep deposit = depositStep();
        blockReturn(deposit.getTransferId());

        assertThatThrownBy(() -> resultService.record(deposit, rejected("423")))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertStep(deposit, TransferStepStatus.REQUESTED, null);
        assertTransfer(TransferStatus.REQUESTED, null, null);
        assertThat(stepRepository.count()).isEqualTo(3); // 막으려고 넣은 줄까지
        assertNothingAnnounced();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void 반환이_성공하면_송금을_실패로_끝내고_완료_시각_없이_알린다(boolean unknownFirst) {
        TransferStep returned = returnStep();
        if (unknownFirst) {
            resultService.record(returned, new TransferResult(TransferOutcome.UNKNOWN, null));
        }

        assertThat(resultService.record(returned, succeeded(RETURNED_AT))).isEmpty();

        assertStep(returned, TransferStepStatus.SUCCEEDED, RETURNED_AT);
        assertTransfer(TransferStatus.FAILED, TransferFailureCode.DEPOSIT_REJECTED_RETURNED, null);
        assertThat(installments()).isEmpty();
        assertThat(events()).containsExactly("transfer-result 10 {\"requestNo\":\"T-1\",\"transferId\":"
                + returned.getTransferId() + ",\"contractId\":10,\"result\":\"FAILED\","
                + "\"failureCode\":\"DEPOSIT_REJECTED_RETURNED\",\"depositedAt\":null}");
    }

    @ParameterizedTest(name = "{0} {1} → {2}, {3}")
    @CsvSource(nullValues = "null", value = {
            "REJECTED, 423, REJECTED, RETURN_HELD, ERROR",
            "REJECTED, null, REJECTED, RETURN_HELD, ERROR", // A0304
            "MAINTENANCE, null, REJECTED, REQUESTED, WARN",
            "NOT_RECEIVED, null, REJECTED, REQUESTED, WARN",
            "UNKNOWN, null, UNKNOWN, UNKNOWN, null"})
    void 반환이_안_됐거나_모르면_알리지_않고_다시_보낼_단계도_없다(
            TransferOutcome outcome, String bankRspCode, TransferStepStatus step, TransferStatus status, String logLevel,
            CapturedOutput output) {
        TransferStep returned = returnStep();
        int logStart = output.getAll().length();

        assertThat(resultService.record(returned, new TransferResult(outcome, null, bankRspCode))).isEmpty();

        assertStep(returned, step, null);
        assertTransfer(status, null, null);
        assertThat(stepRepository.count()).isEqualTo(3);
        assertNothingAnnounced();
        String log = output.getAll().substring(logStart);
        if (logLevel == null) {
            assertThat(log).doesNotContainPattern("(WARN|ERROR) .*TransferResultService");
        } else {
            assertThat(log).containsPattern(logLevel + " .*TransferResultService .*transferId="
                    + returned.getTransferId() + " contractId=10 .*" + (bankRspCode == null ? "" : bankRspCode));
        }
    }

    @Test
    void 반환_성공을_저장하다_알림에서_실패하면_모두_되돌려진다() {
        TransferStep returned = returnStep();
        // 아웃박스에 넣은 뒤에 실패시켜, 들어간 줄도 사라지는지 본다
        doAnswer(call -> {
            call.callRealMethod();
            assertThat(events()).hasSize(1); // 같은 트랜잭션이라 보인다
            throw new IllegalStateException("가짜 실패");
        }).when(AopTestUtils.<EventPublisher>getTargetObject(eventPublisher)).publish(any(), any(), any());

        assertThatThrownBy(() -> resultService.record(returned, succeeded(RETURNED_AT)))
                .isInstanceOf(IllegalStateException.class).hasMessage("가짜 실패");

        assertStep(returned, TransferStepStatus.REQUESTED, null);
        assertTransfer(TransferStatus.REQUESTED, null, null);
        assertNothingAnnounced();
    }

    @Test
    void 입금_성공을_저장하다_회차에서_실패하면_모두_되돌려진다() {
        TransferStep deposit = depositStep(
                new ScheduleItem("1", DUE_DATE, 400L), new ScheduleItem("2", DUE_DATE.plusDays(1), 600L));
        // 둘째 회차만 유일 제약에 걸리게 한다
        jdbcClient.sql("""
                INSERT INTO tb_rpmt_inst_d (ctrt_sn, ctrt_ver_no, doc_no, inst_no, inst_indct_nm, dudt_ymd,
                                            prn_clm_amt, int_clm_amt, stts_cd)
                VALUES (10, 1, 'L-old', 2, '9', '2027-01-01', 1, 0, 'SCHEDULED')""").update();

        assertThatThrownBy(() -> resultService.record(deposit, succeeded(DEPOSITED_AT)))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertStep(deposit, TransferStepStatus.REQUESTED, null);
        assertTransfer(TransferStatus.REQUESTED, null, null);
        assertThat(installments()).hasSize(1).first().asString().contains("L-old");
        assertThat(events()).isEmpty();
    }

    @Test
    void 확정된_출금에_결과가_또_오면_아무것도_바뀌지_않는다() {
        TransferStep withdraw = accept();
        resultService.record(withdraw, succeeded(WITHDRAWN_AT));

        assertThat(resultService.record(withdraw, succeeded(WITHDRAWN_AT.plusSeconds(60)))).isEmpty();
        assertThat(resultService.record(withdraw, new TransferResult(TransferOutcome.REJECTED, null, "422"))).isEmpty();
        assertThat(resultService.record(withdraw, new TransferResult(TransferOutcome.UNKNOWN, null))).isEmpty();

        assertStep(withdraw, TransferStepStatus.SUCCEEDED, WITHDRAWN_AT);
        assertTransfer(TransferStatus.REQUESTED, null, null);
        assertThat(stepRepository.count()).isEqualTo(2);
        assertNothingAnnounced();
    }

    @Test
    void 확정된_입금에_결과가_또_오면_회차와_알림이_늘지_않는다() {
        TransferStep deposit = depositStep();
        resultService.record(deposit, succeeded(DEPOSITED_AT));

        assertThat(resultService.record(deposit, succeeded(DEPOSITED_AT.plusSeconds(60)))).isEmpty();
        assertThat(resultService.record(deposit, new TransferResult(TransferOutcome.UNKNOWN, null))).isEmpty();

        assertStep(deposit, TransferStepStatus.SUCCEEDED, DEPOSITED_AT);
        assertTransfer(TransferStatus.SUCCEEDED, null, DEPOSITED_AT);
        assertThat(installments()).hasSize(1);
        assertThat(events()).hasSize(1);
    }

    @Test
    void 거절된_입금에_결과가_또_오면_반환_줄이_늘지_않는다() {
        TransferStep deposit = depositStep();
        resultService.record(deposit, rejected("423"));

        assertThat(resultService.record(deposit, rejected("423"))).isEmpty();
        assertThat(resultService.record(deposit, succeeded(DEPOSITED_AT))).isEmpty();

        assertStep(deposit, TransferStepStatus.REJECTED, null);
        assertTransfer(TransferStatus.REQUESTED, null, null);
        assertThat(stepRepository.count()).isEqualTo(3);
        assertNothingAnnounced();
    }

    @Test
    void 확정된_반환에_결과가_또_오면_아무것도_바뀌지_않는다() {
        TransferStep returned = returnStep();
        resultService.record(returned, succeeded(RETURNED_AT));

        assertThat(resultService.record(returned, succeeded(RETURNED_AT.plusSeconds(60)))).isEmpty();
        assertThat(resultService.record(returned, rejected("423"))).isEmpty();

        assertStep(returned, TransferStepStatus.SUCCEEDED, RETURNED_AT);
        assertTransfer(TransferStatus.FAILED, TransferFailureCode.DEPOSIT_REJECTED_RETURNED, null);
        assertThat(stepRepository.count()).isEqualTo(3);
        assertThat(events()).hasSize(1);
    }

    @ParameterizedTest
    @EnumSource
    void 단계는_바뀌는데_송금이_안_바뀌면_단계도_되돌려진다(TransferOutcome outcome) {
        TransferStep withdraw = accept();
        holdTransfer();
        assertRolledBack(withdraw, outcome);
    }

    @ParameterizedTest
    @EnumSource
    void 입금_단계도_송금이_안_바뀌면_되돌려진다(TransferOutcome outcome) {
        TransferStep deposit = depositStep();
        holdTransfer();
        assertRolledBack(deposit, outcome);
    }

    @ParameterizedTest
    @EnumSource
    void 반환_단계도_송금이_안_바뀌면_되돌려진다(TransferOutcome outcome) {
        TransferStep returned = returnStep();
        holdTransfer();
        assertRolledBack(returned, outcome);
    }

    private void assertRolledBack(TransferStep step, TransferOutcome outcome) {
        long steps = stepRepository.count();
        TransferResult result = new TransferResult(outcome, outcome == TransferOutcome.SUCCEEDED ? DEPOSITED_AT : null);

        assertThatThrownBy(() -> resultService.record(step, result)).isInstanceOf(BusinessException.class);

        assertStep(step, TransferStepStatus.REQUESTED, null);
        assertTransfer(TransferStatus.RETURN_HELD, null, null);
        assertThat(stepRepository.count()).isEqualTo(steps);
        assertNothingAnnounced();
    }

    /** 결과를 저장할 수 없는 상태로 바꿔 송금 변경이 0줄이 되게 한다. */
    private void holdTransfer() {
        long id = onlyTransfer().getId();
        transactionTemplate.executeWithoutResult(tx -> assertThat(transferRepository.changeStatus(
                id, List.of(TransferStatus.REQUESTED), TransferStatus.RETURN_HELD, "SVC:trade-service")).isEqualTo(1));
    }

    private TransferStep accept(ScheduleItem... schedule) {
        return transferService.acceptDisbursement(new TransferDisburseRequest(
                "T-1", "00000000-0000-0000-0000-000000000001", 10, "L-10", 1000,
                new Party(1, SENDER_FINTECH, SENDER_NAME), new Party(2, RECEIVER_FINTECH, RECEIVER_NAME),
                schedule.length == 0 ? List.of(new ScheduleItem("1", DUE_DATE, 1000L)) : List.of(schedule)))
                .orElseThrow();
    }

    private TransferStep depositStep(ScheduleItem... schedule) {
        return resultService.record(accept(schedule), succeeded(WITHDRAWN_AT)).orElseThrow();
    }

    private TransferStep returnStep() {
        return resultService.record(depositStep(), rejected("423")).orElseThrow();
    }

    /** 같은 차례의 반환 줄을 미리 넣어 반환 저장이 유일 제약에 걸리게 한다. */
    private void blockReturn(long transferId) {
        jdbcClient.sql("""
                INSERT INTO tb_rmt_stp_d (rmt_sn, stp_type_cd, stp_seq, bank_dlng_id, fntc_utztn_no, amt, stts_cd, dmnd_dt)
                VALUES (?, 'RETURN', 1, 'M202612345U999999999', ?, 1000, 'REJECTED', NOW(3))""")
                .params(transferId, SENDER_FINTECH).update();
    }

    private static TransferResult rejected(String bankRspCode) {
        return new TransferResult(TransferOutcome.REJECTED, null, bankRspCode);
    }

    private static TransferResult succeeded(Instant completedAt) {
        return new TransferResult(TransferOutcome.SUCCEEDED, completedAt);
    }

    private Transfer onlyTransfer() {
        List<Transfer> transfers = transferRepository.findAll();
        assertThat(transfers).hasSize(1);
        return transfers.getFirst();
    }

    private void assertTransfer(TransferStatus status, TransferFailureCode failureCode, Instant completedAt) {
        Transfer transfer = onlyTransfer();
        assertThat(transfer.getStatus()).isEqualTo(status);
        assertThat(transfer.getFailureCode()).isEqualTo(failureCode);
        assertThat(transfer.getCompletedAt()).isEqualTo(completedAt);
    }

    private void assertStep(TransferStep step, TransferStepStatus status, Instant completedAt) {
        TransferStep saved = stepRepository.findById(step.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(status);
        assertThat(saved.getCompletedAt()).isEqualTo(completedAt);
    }

    private void assertNothingAnnounced() {
        assertThat(installments()).isEmpty();
        assertThat(events()).isEmpty();
    }

    private List<String> installments() {
        return jdbcClient.sql("""
                SELECT CONCAT(ctrt_sn, ' v', ctrt_ver_no, ' ', doc_no, ' ', inst_no, ' ', inst_indct_nm, ' ', dudt_ymd,
                              ' ', prn_clm_amt, '+', int_clm_amt, '=', clm_amt, ' ', stts_cd)
                  FROM tb_rpmt_inst_d ORDER BY ctrt_sn, inst_no""").query(String.class).list();
    }

    /** 아웃박스에 쌓인 이벤트. 토픽 · 키 · 본문을 이어 붙인다. */
    private List<String> events() {
        return jdbcClient.sql("SELECT CONCAT(evt_type_cd, ' ', aggr_sn, ' ', telgm_cn) FROM tb_otbx_evt_t ORDER BY sn")
                .query(String.class).list();
    }
}
