package com.br.trade.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.br.trade.entity.Installment;
import com.br.trade.entity.InstallmentStatus;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepStatus;
import com.br.trade.entity.TransferStepType;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

// validate: 엔티티의 칸 이름 · 타입이 Flyway 표와 다르면 켜지지 않는다
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
class TransferRepositoryTest {

    private static final String ACTOR = "MBR:77";
    private static final Instant REQUESTED_AT = Instant.parse("2026-12-28T15:30:00.123Z");
    private static final Instant COMPLETED_AT = Instant.parse("2026-12-28T15:30:01.456Z");
    private static final String SENDER_FINTECH = "120202699999999999999901";
    private static final String RECEIVER_FINTECH = "120202699999999999999902";
    private static final String SCHEDULE = "[{\"label\":\"1회차\", \"amount\":1000}]";

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    TransferRepository transferRepository;
    @Autowired
    TransferStepRepository stepRepository;
    @Autowired
    InstallmentRepository installmentRepository;
    @Autowired
    EntityManager entityManager;
    @Autowired
    PlatformTransactionManager transactionManager;

    @Test
    void 저장한_송금이_그대로_읽힌다() {
        long id = saveTransfer().getId();
        entityManager.clear();

        Transfer saved = transferRepository.findById(id).orElseThrow();
        assertThat(saved.getRequestNo()).isEqualTo("T-20261229-0001");
        assertThat(saved.getIdemKey()).isEqualTo("00000000-0000-0000-0000-000000000001");
        assertThat(saved.getContractId()).isEqualTo(10L);
        assertThat(saved.getContractNo()).isEqualTo("L-20261229-0001");
        assertThat(saved.getKind()).isEqualTo(TransferKind.DISBURSE);
        assertThat(saved.getSenderId()).isEqualTo(1L);
        assertThat(saved.getReceiverId()).isEqualTo(2L);
        assertThat(saved.getSenderName()).isEqualTo("가짜보냄");
        assertThat(saved.getReceiverName()).isEqualTo("가짜받음");
        assertThat(saved.getSenderFintechUseNum()).isEqualTo(SENDER_FINTECH);
        assertThat(saved.getReceiverFintechUseNum()).isEqualTo(RECEIVER_FINTECH);
        assertThat(saved.getAmount()).isEqualTo(1000L);
        assertThat(saved.getSchedule()).isEqualTo(SCHEDULE);
        assertThat(saved.getStatus()).isEqualTo(TransferStatus.REQUESTED);
        assertThat(saved.getRequestedAt()).isEqualTo(REQUESTED_AT);
        assertThat(saved.getCreatedBy()).isNotBlank().isEqualTo(saved.getUpdatedBy());
        // DB에는 UTC로 들어간다
        assertThat(entityManager.createNativeQuery("select cast(dmnd_dt as char) from tb_rmt_t where sn = :id")
                .setParameter("id", id).getSingleResult()).isEqualTo("2026-12-28 15:30:00.123");
    }

    @Test
    void 저장한_단계가_그대로_읽힌다() {
        Transfer transfer = saveTransfer();
        long id = saveStep(transfer, TransferStepType.WITHDRAW, 1).getId();
        entityManager.clear();

        TransferStep saved = stepRepository.findById(id).orElseThrow();
        assertThat(saved.getTransferId()).isEqualTo(transfer.getId());
        assertThat(saved.getType()).isEqualTo(TransferStepType.WITHDRAW);
        assertThat(saved.getSeq()).isEqualTo(1);
        assertThat(saved.getBankTranId()).isEqualTo("M202612345U000000001");
        assertThat(saved.getFintechUseNum()).isEqualTo(SENDER_FINTECH);
        assertThat(saved.getAmount()).isEqualTo(1000L);
        assertThat(saved.getStatus()).isEqualTo(TransferStepStatus.REQUESTED);
        assertThat(saved.getRequestedAt()).isEqualTo(REQUESTED_AT);
        assertThat(saved.getCompletedAt()).isNull();
    }

    @ParameterizedTest
    @EnumSource(value = TransferStepStatus.class, names = {"REQUESTED", "UNKNOWN"})
    void 확정되지_않은_단계는_finish가_1줄을_바꾸고_수정자가_남는다(TransferStepStatus before) {
        long id = stepIn(before);

        assertThat(stepRepository.finish(id, TransferStepStatus.SUCCEEDED, COMPLETED_AT, ACTOR)).isEqualTo(1);

        TransferStep step = stepRepository.findById(id).orElseThrow();
        assertThat(step.getStatus()).isEqualTo(TransferStepStatus.SUCCEEDED);
        assertThat(step.getCompletedAt()).isEqualTo(COMPLETED_AT);
        assertThat(step.getUpdatedBy()).isEqualTo(ACTOR);
        assertThat(step.getCreatedBy()).isNotEqualTo(ACTOR);
    }

    @ParameterizedTest
    @EnumSource(value = TransferStepStatus.class, names = {"SUCCEEDED", "REJECTED"})
    void 확정된_단계는_finish가_0줄이고_그대로다(TransferStepStatus before) {
        long id = stepIn(before);
        TransferStepStatus other = before == TransferStepStatus.SUCCEEDED
                ? TransferStepStatus.REJECTED : TransferStepStatus.SUCCEEDED;

        assertThat(stepRepository.finish(id, other,
                other == TransferStepStatus.SUCCEEDED ? COMPLETED_AT.plusSeconds(60) : null, ACTOR)).isZero();

        TransferStep step = stepRepository.findById(id).orElseThrow();
        assertThat(step.getStatus()).isEqualTo(before);
        assertThat(step.getCompletedAt()).isEqualTo(before == TransferStepStatus.SUCCEEDED ? COMPLETED_AT : null);
        assertThat(step.getUpdatedBy()).isNotEqualTo(ACTOR);
    }

    @Test
    void 성공인데_완료_시각이_없으면_DB가_막는다() {
        long id = stepIn(TransferStepStatus.REQUESTED);

        assertThatThrownBy(() -> stepRepository.finish(id, TransferStepStatus.SUCCEEDED, null, ACTOR))
                .hasStackTraceContaining("ck_rmt_stp_cmptn");
    }

    @Test
    void 송금_상태가_from에_있으면_1줄을_바꾼다() {
        long id = saveTransfer().getId();

        assertThat(transferRepository.changeStatus(id, List.of(TransferStatus.UNKNOWN, TransferStatus.REQUESTED),
                TransferStatus.SUCCEEDED, ACTOR)).isEqualTo(1);

        assertThat(transferRepository.findStatus(id)).contains(TransferStatus.SUCCEEDED);
        assertThat(transferRepository.findById(id).orElseThrow().getUpdatedBy()).isEqualTo(ACTOR);
    }

    @Test
    void 송금_상태가_from에_없으면_0줄이고_그대로다() {
        long id = saveTransfer().getId();

        assertThat(transferRepository.changeStatus(id, List.of(TransferStatus.UNKNOWN), TransferStatus.FAILED, ACTOR))
                .isZero();

        assertThat(transferRepository.findStatus(id)).contains(TransferStatus.REQUESTED);
        assertThat(transferRepository.findById(id).orElseThrow().getUpdatedBy()).isNotEqualTo(ACTOR);
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = {"SUCCEEDED", "FAILED"})
    void 확정된_송금은_from에_넣어도_0줄이고_그대로다(TransferStatus settled) {
        long id = saveTransfer().getId();
        assertThat(transferRepository.changeStatus(id, List.of(TransferStatus.REQUESTED), settled, "SVC:trade-service"))
                .isEqualTo(1);

        assertThat(transferRepository.changeStatus(id, List.of(TransferStatus.values()), TransferStatus.UNKNOWN, ACTOR))
                .isZero();

        assertThat(transferRepository.findStatus(id)).contains(settled);
        assertThat(transferRepository.findById(id).orElseThrow().getUpdatedBy()).isNotEqualTo(ACTOR);
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = {"REQUESTED", "UNKNOWN"})
    void 진행_중인_송금은_settle이_상태와_실패_이유를_함께_바꾼다(TransferStatus before) {
        long id = transferIn(before);

        assertThat(transferRepository.settle(id, TransferStatus.FAILED, TransferFailureCode.ACCOUNT_CLOSED, null, ACTOR))
                .isEqualTo(1);

        Transfer transfer = transferRepository.findById(id).orElseThrow();
        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(transfer.getFailureCode()).isEqualTo(TransferFailureCode.ACCOUNT_CLOSED);
        assertThat(transfer.getCompletedAt()).isNull();
        assertThat(transfer.getUpdatedBy()).isEqualTo(ACTOR);
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = {"SUCCEEDED", "FAILED", "RETURN_HELD"})
    void 끝났거나_반환_보류인_송금은_settle이_0줄이고_그대로다(TransferStatus before) {
        long id = transferIn(before);

        assertThat(transferRepository.settle(id, TransferStatus.SUCCEEDED, null, COMPLETED_AT, ACTOR)).isZero();

        Transfer transfer = transferRepository.findById(id).orElseThrow();
        assertThat(transfer.getStatus()).isEqualTo(before);
        assertThat(transfer.getCompletedAt()).isNull();
        assertThat(transfer.getUpdatedBy()).isNotEqualTo(ACTOR);
    }

    @Test
    void 결과를_모르는_단계는_REQUESTED로_되돌리지_않는다() {
        long id = stepIn(TransferStepStatus.UNKNOWN);

        assertThat(stepRepository.finish(id, TransferStepStatus.REQUESTED, null, ACTOR)).isZero();

        TransferStep step = stepRepository.findById(id).orElseThrow();
        assertThat(step.getStatus()).isEqualTo(TransferStepStatus.UNKNOWN);
        assertThat(step.getUpdatedBy()).isNotEqualTo(ACTOR);
    }

    @Test
    void 보낸_단계의_결과를_모르면_UNKNOWN으로_1줄을_바꾼다() {
        long id = stepIn(TransferStepStatus.REQUESTED);

        assertThat(stepRepository.finish(id, TransferStepStatus.UNKNOWN, null, ACTOR)).isEqualTo(1);

        assertThat(stepRepository.findById(id).orElseThrow().getStatus()).isEqualTo(TransferStepStatus.UNKNOWN);
    }

    @ParameterizedTest
    @EnumSource(value = TransferStepStatus.class, names = "REJECTED", mode = EnumSource.Mode.EXCLUDE)
    void 살아_있는_입금이_있으면_반환_줄이_들어가지_않는다(TransferStepStatus deposit) {
        Transfer transfer = saveTransfer();
        moveTo(saveStep(transfer, TransferStepType.DEPOSIT, 1).getId(), deposit);

        assertThatThrownBy(() -> saveStep(transfer, TransferStepType.RETURN, 2))
                .hasStackTraceContaining("uk_rmt_stp_actvtn_dpst_gvbk_key");
    }

    @Test
    void 입금이_거절로_끝났으면_반환_줄이_들어간다() {
        Transfer transfer = saveTransfer();
        moveTo(saveStep(transfer, TransferStepType.DEPOSIT, 1).getId(), TransferStepStatus.REJECTED);

        assertThat(saveStep(transfer, TransferStepType.RETURN, 2).getId()).isNotNull();
    }

    @ParameterizedTest
    @CsvSource({"REQUESTED, REQUESTED", "REQUESTED, UNKNOWN", "UNKNOWN, REQUESTED", "UNKNOWN, UNKNOWN"})
    void 확인할_단계는_요청한_지_1분이_넘은_것만_준다(TransferStatus transferStatus, TransferStepStatus stepStatus) {
        long id = saveStep(savedIn(transferStatus), TransferStepType.WITHDRAW, 1).getId();
        moveTo(id, stepStatus);

        // 1분 = REQUESTED_AT이 지금 - 1분과 같을 때는 아직 아니다
        assertThat(stepRepository.findUnconfirmed(REQUESTED_AT)).isEmpty();
        assertThat(stepRepository.findUnconfirmed(REQUESTED_AT.plusMillis(1)))
                .extracting(TransferStep::getId).containsExactly(id);
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = {"SUCCEEDED", "FAILED", "RETURN_HELD"})
    void 끝났거나_반환_보류인_송금의_단계는_확인하지_않는다(TransferStatus status) {
        saveStep(savedIn(status), TransferStepType.WITHDRAW, 1);

        assertThat(stepRepository.findUnconfirmed(REQUESTED_AT.plusSeconds(3600))).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = TransferStepStatus.class, names = {"SUCCEEDED", "REJECTED"})
    void 확정된_단계는_확인하지_않는다(TransferStepStatus status) {
        stepIn(status);

        assertThat(stepRepository.findUnconfirmed(REQUESTED_AT.plusSeconds(3600))).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "REQUESTED, DEPOSIT, REJECTED, true",
            "REQUESTED, RETURN, REJECTED, true",
            "REQUESTED, WITHDRAW, REJECTED, false",
            "REQUESTED, DEPOSIT, UNKNOWN, false",
            "REQUESTED, DEPOSIT, REQUESTED, false",
            "UNKNOWN, RETURN, REJECTED, false",
            "RETURN_HELD, RETURN, REJECTED, false",
            "FAILED, RETURN, REJECTED, false",
            "SUCCEEDED, DEPOSIT, REJECTED, false"})
    void 다시_보낼_단계는_진행_중인_송금의_거절된_입금과_반환뿐이다(
            TransferStatus transferStatus, TransferStepType type, TransferStepStatus stepStatus, boolean found) {
        long id = saveStep(savedIn(transferStatus), type, 1).getId();
        moveTo(id, stepStatus);

        assertThat(stepRepository.findResendable()).extracting(TransferStep::getId)
                .isEqualTo(found ? List.of(id) : List.of());
    }

    @Test
    void 뒤에_다른_단계가_있는_거절된_입금은_다시_보내지_않는다() {
        Transfer transfer = saveTransfer();
        moveTo(saveStep(transfer, TransferStepType.DEPOSIT, 1).getId(), TransferStepStatus.REJECTED);
        TransferStep last = saveStep(transfer, TransferStepType.RETURN, 2);

        assertThat(stepRepository.findResendable()).isEmpty();
        assertThat(stepRepository.findFirstByTransferIdOrderByIdDesc(transfer.getId()).orElseThrow().getId())
                .isEqualTo(last.getId());
    }

    @Test
    void 계약의_모든_회차를_상환일_버전_회차_번호_순서로_준다() {
        long second = saveInstallment(10L, 2, 2, "2027-03-31").getId();
        long newVersionSameDay = saveInstallment(10L, 2, 1, "2027-02-28").getId();
        long sameDayLater = saveInstallment(10L, 1, 3, "2027-02-28").getId();
        long sameDay = saveInstallment(10L, 1, 2, "2027-02-28").getId();
        long first = saveInstallment(10L, 1, 1, "2027-01-31").getId();
        saveInstallment(11L, 1, 1, "2027-01-31"); // 다른 계약

        assertThat(installmentRepository.findByContractIdOrderByDueDateAscContractVersionAscInstallmentNoAsc(10L))
                .extracting(Installment::getId)
                .containsExactly(first, sameDay, sameDayLater, newVersionSameDay, second);
    }

    @Test
    void 계약의_성공한_갚기만_준다() {
        long disbursement = saveTransfer().getId();
        transferRepository.settle(disbursement, TransferStatus.SUCCEEDED, null, COMPLETED_AT, ACTOR);
        long repaid = saveRepayment(10L, 1).getId();
        transferRepository.settle(repaid, TransferStatus.SUCCEEDED, null, COMPLETED_AT, ACTOR);
        long failed = saveRepayment(10L, 2).getId();
        transferRepository.settle(failed, TransferStatus.FAILED, null, null, ACTOR);
        saveRepayment(10L, 3);
        long other = saveRepayment(11L, 4).getId();
        transferRepository.settle(other, TransferStatus.SUCCEEDED, null, COMPLETED_AT, ACTOR);

        assertThat(transferRepository.findByContractIdAndKindAndStatus(10L, TransferKind.REPAY, TransferStatus.SUCCEEDED))
                .extracting(Transfer::getId).containsExactly(repaid);
    }

    @Test
    void 계약의_성공한_송금을_종류와_상관없이_끝난_시각과_번호_순서로_준다() {
        long late = settled(saveRepayment(10L, 1), TransferStatus.SUCCEEDED, COMPLETED_AT.plusSeconds(60));
        long tied = settled(saveRepayment(10L, 2), TransferStatus.SUCCEEDED, COMPLETED_AT.plusSeconds(60));
        settled(saveRepayment(10L, 3), TransferStatus.FAILED, null);
        long disbursed = settled(saveTransfer(), TransferStatus.SUCCEEDED, COMPLETED_AT);
        saveRepayment(10L, 4);
        settled(saveRepayment(11L, 5), TransferStatus.SUCCEEDED, COMPLETED_AT);

        assertThat(transferRepository.findByContractIdAndStatusOrderByCompletedAtAscIdAsc(10L, TransferStatus.SUCCEEDED))
                .extracting(Transfer::getId).containsExactly(disbursed, late, tied);
    }

    @Test
    void 준_송금들의_성공한_단계만_준다() {
        Transfer first = saveTransfer();
        Transfer second = saveRepayment(10L, 1);
        Transfer other = saveRepayment(11L, 2);
        long withdraw = saveStep(first, TransferStepType.WITHDRAW, 1).getId();
        long rejected = saveStep(first, TransferStepType.DEPOSIT, 2).getId();
        long repaid = saveStep(second, TransferStepType.WITHDRAW, 3).getId();
        saveStep(second, TransferStepType.DEPOSIT, 4);
        long notAsked = saveStep(other, TransferStepType.WITHDRAW, 5).getId();
        moveTo(withdraw, TransferStepStatus.SUCCEEDED);
        moveTo(rejected, TransferStepStatus.REJECTED);
        moveTo(repaid, TransferStepStatus.SUCCEEDED);
        moveTo(notAsked, TransferStepStatus.SUCCEEDED);

        assertThat(stepRepository.findByTransferIdInAndStatus(
                List.of(first.getId(), second.getId()), TransferStepStatus.SUCCEEDED))
                .extracting(TransferStep::getId).containsExactlyInAnyOrder(withdraw, repaid);
    }

    @ParameterizedTest
    @CsvSource({"WITHDRAW, SUCCEEDED, true", "WITHDRAW, REQUESTED, false", "WITHDRAW, UNKNOWN, false",
            "WITHDRAW, REJECTED, false", "DEPOSIT, SUCCEEDED, false", "RETURN, SUCCEEDED, false"})
    void 성공한_출금_단계만_준다(TransferStepType type, TransferStepStatus status, boolean found) {
        Transfer transfer = saveTransfer();
        moveTo(saveStep(transfer, type, 1).getId(), status);

        assertThat(stepRepository.findSucceededWithdrawal(transfer.getId()).isPresent()).isEqualTo(found);
    }

    @ParameterizedTest
    @EnumSource(value = InstallmentStatus.class, names = {"SCHEDULED", "OVERDUE"})
    void 안_갚은_회차는_markPaid가_1줄을_바꾸고_갚은_금액과_수정자가_남는다(InstallmentStatus before) {
        long id = saveInstallment(10L, 1, 1, "2027-01-31").getId();
        long other = saveInstallment(10L, 1, 2, "2027-02-28").getId();
        entityManager.createNativeQuery("update tb_rpmt_inst_d set int_clm_amt = 50, stts_cd = :status where sn = :id")
                .setParameter("status", before.name()).setParameter("id", id).executeUpdate();

        assertThat(installmentRepository.markPaid(id, ACTOR)).isEqualTo(1);

        assertThat(installmentRepository.findStatus(id)).contains(InstallmentStatus.PAID);
        Installment paid = installmentRepository.findById(id).orElseThrow();
        assertThat(paid.getPaidPrincipal()).isEqualTo(1000L);
        assertThat(paid.getPaidInterest()).isEqualTo(50L);
        assertThat(paid.getUpdatedBy()).isEqualTo(ACTOR);
        Installment untouched = installmentRepository.findById(other).orElseThrow();
        assertThat(untouched.getStatus()).isEqualTo(InstallmentStatus.SCHEDULED);
        assertThat(untouched.getPaidPrincipal()).isZero();
        assertThat(untouched.getUpdatedBy()).isNotEqualTo(ACTOR);
    }

    @ParameterizedTest
    @EnumSource(value = InstallmentStatus.class, names = {"PAID", "SUPERSEDED"})
    void 갚았거나_대체된_회차는_markPaid가_0줄이고_그대로다(InstallmentStatus before) {
        long id = saveInstallment(10L, 1, 1, "2027-01-31").getId();
        entityManager.createNativeQuery(
                        "update tb_rpmt_inst_d set pay_prn_amt = :paid, stts_cd = :status where sn = :id")
                .setParameter("paid", before == InstallmentStatus.PAID ? 1000 : 0)
                .setParameter("status", before.name()).setParameter("id", id).executeUpdate();

        assertThat(installmentRepository.markPaid(id, ACTOR)).isZero();

        assertThat(installmentRepository.findStatus(id)).contains(before);
        assertThat(installmentRepository.findById(id).orElseThrow().getUpdatedBy()).isNotEqualTo(ACTOR);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void 잠그고_읽으면_그_계약의_회차만_id_순서로_주고_다른_트랜잭션이_잠글_수_없다() {
        try {
            long later = saveInstallment(10L, 1, 2, "2027-02-28").getId();
            long earlier = saveInstallment(10L, 1, 1, "2027-01-31").getId();
            saveInstallment(11L, 1, 1, "2027-01-31");
            TransactionTemplate another = new TransactionTemplate(transactionManager);
            another.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

            new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                assertThat(installmentRepository.findByContractIdForUpdate(10L))
                        .extracting(Installment::getId).containsExactly(later, earlier);

                assertThat(another.<List<?>>execute(tx2 -> entityManager.createNativeQuery(
                        "select sn from tb_rpmt_inst_d where ctrt_sn = 10 for update skip locked").getResultList()))
                        .isEmpty();
            });
        } finally {
            installmentRepository.deleteAllInBatch();
        }
    }

    private Installment saveInstallment(long contractId, int version, int no, String dueDate) {
        return installmentRepository.saveAndFlush(Installment.builder()
                .contractId(contractId).contractVersion(version).contractNo("L-TEST").installmentNo(no)
                .label(String.valueOf(no)).dueDate(LocalDate.parse(dueDate)).principal(1000L).interest(0L).build());
    }

    private Transfer saveRepayment(long contractId, int no) {
        long installmentId = saveInstallment(contractId, 1, no, "2027-01-31").getId();
        return transferRepository.saveAndFlush(Transfer.builder()
                .requestNo("R-TEST-" + no).idemKey("00000000-0000-0000-0000-10000000000" + no)
                .contractId(contractId).contractNo("L-TEST").kind(TransferKind.REPAY).installmentId(installmentId)
                .senderId(2L).receiverId(1L).senderName("가짜받음").receiverName("가짜보냄")
                .senderFintechUseNum(RECEIVER_FINTECH).receiverFintechUseNum(SENDER_FINTECH)
                .amount(1000L).requestedAt(REQUESTED_AT).build());
    }

    private long settled(Transfer transfer, TransferStatus to, Instant completedAt) {
        assertThat(transferRepository.settle(transfer.getId(), to, null, completedAt, ACTOR)).isEqualTo(1);
        return transfer.getId();
    }

    private Transfer savedIn(TransferStatus status) {
        Transfer transfer = saveTransfer();
        if (status != TransferStatus.REQUESTED) {
            transferRepository.changeStatus(transfer.getId(), List.of(TransferStatus.REQUESTED), status, "SVC:trade-service");
        }
        return transfer;
    }

    private Transfer saveTransfer() {
        return transferRepository.saveAndFlush(Transfer.builder()
                .requestNo("T-20261229-0001").idemKey("00000000-0000-0000-0000-000000000001")
                .contractId(10L).contractNo("L-20261229-0001").kind(TransferKind.DISBURSE)
                .senderId(1L).receiverId(2L).senderName("가짜보냄").receiverName("가짜받음")
                .senderFintechUseNum(SENDER_FINTECH).receiverFintechUseNum(RECEIVER_FINTECH)
                .amount(1000L).schedule(SCHEDULE).requestedAt(REQUESTED_AT).build());
    }

    private TransferStep saveStep(Transfer transfer, TransferStepType type, int serial) {
        return stepRepository.saveAndFlush(TransferStep.builder()
                .transferId(transfer.getId()).type(type).seq(1)
                .bankTranId("M202612345U%09d".formatted(serial))
                .fintechUseNum(type == TransferStepType.DEPOSIT ? RECEIVER_FINTECH : SENDER_FINTECH)
                .amount(transfer.getAmount()).requestedAt(REQUESTED_AT).build());
    }

    private long transferIn(TransferStatus status) {
        long id = saveTransfer().getId();
        assertThat(transferRepository.changeStatus(id, List.of(TransferStatus.REQUESTED), status, "SVC:trade-service"))
                .isEqualTo(1);
        return id;
    }

    private long stepIn(TransferStepStatus status) {
        long id = saveStep(saveTransfer(), TransferStepType.WITHDRAW, 1).getId();
        moveTo(id, status);
        return id;
    }

    private void moveTo(long stepId, TransferStepStatus status) {
        if (status != TransferStepStatus.REQUESTED) {
            assertThat(stepRepository.finish(stepId, status,
                    status == TransferStepStatus.SUCCEEDED ? COMPLETED_AT : null, "SVC:trade-service")).isEqualTo(1);
        }
    }
}
