package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.client.ContractClient;
import com.br.trade.dto.contract.ContractPartyResponse;
import com.br.trade.dto.installment.InstallmentListResponse;
import com.br.trade.dto.installment.InstallmentListResponse.Item;
import com.br.trade.dto.transfer.TransferStatusResponse;
import com.br.trade.entity.InstallmentStatus;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepStatus;
import com.br.trade.entity.TransferStepType;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferStepRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.function.IntSupplier;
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
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** API-TR-03의 당사자 확인과 값. contract만 가짜다. Outbox 발행기는 이 슬라이스에 없어 로컬 Kafka로 나가지 않는다. */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class InstallmentQueryServiceTest {

    private static final long CONTRACT_ID = 10L;
    private static final long LENDER = 1L;
    private static final long BORROWER = 2L;
    private static final long STRANGER = 3L;
    private static final String LENDER_FINTECH = "120202699999999999999901";
    private static final String BORROWER_FINTECH = "120202699999999999999902";
    private static final Instant REQUESTED_AT = Instant.parse("2026-12-29T03:00:00Z");
    private static final Instant DISBURSED_AT = Instant.parse("2026-12-29T03:00:01.234Z");
    private static final Instant REPAID_AT = Instant.parse("2027-01-31T05:00:00.567Z");

    /** 기본 격리 수준을 일부러 낮춘다. MariaDB 기본값(REPEATABLE READ)이면 코드에 격리 수준이 없어도 통과한다. */
    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"))
            .withCommand("--transaction-isolation=READ-COMMITTED");

    @Autowired
    InstallmentRepository installmentRepository;
    @MockitoSpyBean
    TransferRepository transferRepository;
    @Autowired
    TransferStepRepository stepRepository;
    @Autowired
    PlatformTransactionManager transactionManager;
    @Autowired
    JdbcClient jdbcClient;

    private final ContractClient contractClient = mock(ContractClient.class);
    private final Clock clock = mock(Clock.class);
    private InstallmentQueryService service;
    private int serial;

    @BeforeEach
    void setUp() {
        stepRepository.deleteAllInBatch();
        transferRepository.deleteAllInBatch();
        installmentRepository.deleteAllInBatch();
        today("2027-01-31");
        service = new InstallmentQueryService(installmentRepository, transferRepository, stepRepository,
                contractClient, transactionManager, clock);
    }

    @AfterEach
    void 로그에_이름과_핀테크이용번호가_없다(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain("가짜보냄", "가짜받음", LENDER_FINTECH, BORROWER_FINTECH);
    }

    // 당사자

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = "FAILED", mode = EnumSource.Mode.EXCLUDE)
    void 실패하지_않은_대여_송금이_있으면_contract를_부르지_않고_남은_NOT_PARTY다(TransferStatus status) {
        disburse(status);
        insertInstallment(1, 1, "1", "2027-01-31", 1000, "SCHEDULED");

        InstallmentListResponse lender = get(LENDER);
        InstallmentListResponse borrower = get(BORROWER);
        assertNotParty(STRANGER);

        if (status == TransferStatus.SUCCEEDED) {
            assertThat(lender.principal()).isEqualTo(borrower.principal()).isEqualTo(3000);
        } else {
            assertEmpty(lender);
            assertEmpty(borrower);
        }
        verifyNoInteractions(contractClient);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void 대여_송금이_없거나_실패한_것뿐이면_트랜잭션_밖에서_contract를_한_번_부른다(boolean failedOnly, CapturedOutput output) {
        if (failedOnly) {
            disburse(TransferStatus.FAILED);
        }
        when(contractClient.getParty(anyLong(), anyLong())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return new ContractPartyResponse(call.getArgument(1, Long.class) != STRANGER, false);
        });

        assertEmpty(get(BORROWER));
        verify(contractClient).getParty(CONTRACT_ID, BORROWER);
        assertNotParty(STRANGER);
        verify(contractClient).getParty(CONTRACT_ID, STRANGER);
        assertThat(output.getAll()).doesNotContain("기록이 없음");
    }

    @Test
    void contract만_송금이_끝났다고_하면_INTERNAL_ERROR이고_WARN을_한_줄_남긴다(CapturedOutput output) {
        when(contractClient.getParty(CONTRACT_ID, LENDER)).thenReturn(new ContractPartyResponse(true, true));

        assertThatThrownBy(() -> get(LENDER)).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.INTERNAL_ERROR));

        assertThat(output.getAll().lines().filter(line -> line.contains("기록이 없음")))
                .singleElement().asString().contains("WARN").endsWith("contractId=10");
    }

    @Test
    void contract가_준_오류는_그대로_나간다() {
        BusinessException error = new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        when(contractClient.getParty(CONTRACT_ID, LENDER)).thenThrow(error);

        assertThatThrownBy(() -> get(LENDER)).isSameAs(error);
    }

    @Test
    void 실패한_뒤_다시_보내_성공한_계약은_성공한_송금으로_답한다() {
        disburse(TransferStatus.FAILED);
        disburse(TransferStatus.SUCCEEDED);

        assertThat(get(LENDER).principal()).isEqualTo(3000);
        assertThat(get(LENDER).disbursedAt()).isEqualTo(DISBURSED_AT);
        verifyNoInteractions(contractClient);
    }

    // 값

    @Test
    void 갚은_돈과_남은_돈을_더하면_원금이고_대체된_회차는_어느_합에도_없다() {
        disburse(TransferStatus.SUCCEEDED);
        long paid = insertInstallment(1, 1, "1", "2027-01-05", 1000, "PAID");
        long superseded = insertInstallment(1, 2, "2", "2027-01-20", 2000, "SUPERSEDED");
        long overdue = insertInstallment(2, 1, "2-1", "2027-01-21", 500, "OVERDUE");
        long scheduled = insertInstallment(2, 2, "2-2", "2027-02-28", 1500, "SCHEDULED");
        repay(paid, 1000, TransferStatus.FAILED);
        repay(paid, 1000, TransferStatus.SUCCEEDED);

        InstallmentListResponse current = get(BORROWER);
        InstallmentListResponse all = service.getInstallments(CONTRACT_ID, BORROWER, true);

        assertThat(List.of(current, all)).allSatisfy(response -> {
            assertThat(response.principal()).isEqualTo(3000);
            assertThat(response.paid()).isEqualTo(1000);
            assertThat(response.remaining()).isEqualTo(2000);
        });
        assertThat(current.installments()).extracting(Item::installmentId).containsExactly(paid, overdue, scheduled);
        assertThat(all.installments())
                .extracting(Item::installmentId, Item::status, Item::overdueDays, Item::paidAt, Item::payable)
                .containsExactly(
                        tuple(paid, InstallmentStatus.PAID, 0L, REPAID_AT, false),
                        tuple(superseded, InstallmentStatus.SUPERSEDED, 0L, null, false),
                        tuple(overdue, InstallmentStatus.OVERDUE, 10L, null, true),
                        tuple(scheduled, InstallmentStatus.SCHEDULED, 0L, null, false));
    }

    @Test
    void 일정을_바꾸기_전에_갚은_회차와_새_일정이_상환일_순서로_나온다() {
        disburse(TransferStatus.SUCCEEDED);
        insertInstallment(2, 1, "3", "2027-03-31", 500, "SCHEDULED");
        insertInstallment(2, 2, "4", "2027-04-30", 500, "SCHEDULED");
        insertInstallment(1, 1, "1", "2027-01-31", 1000, "PAID");
        insertInstallment(1, 2, "2", "2027-02-28", 1000, "PAID");

        assertThat(get(LENDER).installments()).extracting(Item::label).containsExactly("1", "2", "3", "4");
    }

    @ParameterizedTest
    @CsvSource({
            "2, 2027-01-30, SCHEDULED, false",
            "2, 2027-01-31, SCHEDULED, true",
            "2, 2027-02-01, SCHEDULED, true",
            "2, 2027-02-01, OVERDUE, true",
            "2, 2027-02-01, PAID, false",
            "1, 2027-02-01, SCHEDULED, false",
            "1, 2027-02-01, OVERDUE, false"})
    void 빌린_사람이_상환일이_된_안_갚은_회차만_갚을_수_있다(long userId, String today, String status, boolean payable) {
        today(today);
        disburse(TransferStatus.SUCCEEDED);
        insertInstallment(1, 1, "1", "2027-01-31", 1000, status);

        assertThat(get(userId).installments()).extracting(Item::payable).containsExactly(payable);
    }

    @ParameterizedTest
    @CsvSource({"2027-01-30T14:59:59.999Z, false", "2027-01-30T15:00:00Z, true"})
    void 날짜는_한국_자정에_바뀐다(String now, boolean payable) {
        when(clock.instant()).thenReturn(Instant.parse(now));
        disburse(TransferStatus.SUCCEEDED);
        insertInstallment(1, 1, "1", "2027-01-31", 1000, "SCHEDULED");

        assertThat(get(BORROWER).installments()).extracting(Item::payable).containsExactly(payable);
    }

    @Test
    void 연체_일수는_OVERDUE에만_있고_조회가_상태를_바꾸지_않는다() {
        today("2027-02-03");
        disburse(TransferStatus.SUCCEEDED);
        insertInstallment(1, 1, "1", "2027-01-31", 1000, "OVERDUE");
        insertInstallment(1, 2, "2", "2027-02-01", 1000, "SCHEDULED");

        assertThat(get(BORROWER).installments()).extracting(Item::status, Item::overdueDays)
                .containsExactly(tuple(InstallmentStatus.OVERDUE, 3L), tuple(InstallmentStatus.SCHEDULED, 0L));
        assertThat(jdbcClient.sql("select stts_cd from tb_rpmt_inst_d where inst_no = 2").query(String.class).single())
                .isEqualTo("SCHEDULED");
    }

    @ParameterizedTest
    @CsvSource({"REQUESTED, REQUESTED", "UNKNOWN, CONFIRMING", "RETURN_HELD, CONFIRMING"})
    void 결과를_모르는_갚기는_두_사람에게_보이고_모든_회차를_갚을_수_없다(TransferStatus status, TransferStatusResponse.Status shown) {
        disburse(TransferStatus.SUCCEEDED);
        long first = insertInstallment(1, 1, "1", "2027-01-05", 1000, "OVERDUE");
        insertInstallment(1, 2, "2", "2027-01-31", 2000, "SCHEDULED");
        Transfer repayment = repay(first, 1000, status);

        InstallmentListResponse response = get(BORROWER);

        assertThat(response.pendingRepayment()).isEqualTo(new TransferStatusResponse(
                repayment.getId(), repayment.getRequestNo(), TransferKind.REPAY, CONTRACT_ID, first, 1000, shown,
                null, null, TransferStatusResponse.NextAction.WAIT, REQUESTED_AT, null, null));
        assertThat(response.installments()).extracting(Item::payable).containsExactly(false, false);
        assertThat(get(LENDER).pendingRepayment()).isEqualTo(response.pendingRepayment());
    }

    @ParameterizedTest
    @EnumSource(value = TransferStepStatus.class, names = {"REQUESTED", "UNKNOWN", "SUCCEEDED"})
    void 출금_시각은_출금이_성공한_뒤에만_있다(TransferStepStatus withdrawal) {
        disburse(TransferStatus.SUCCEEDED);
        Transfer repayment = repay(insertInstallment(1, 1, "1", "2027-01-31", 1000, "SCHEDULED"), 1000,
                TransferStatus.REQUESTED);
        long stepId = stepRepository.save(TransferStep.builder()
                .transferId(repayment.getId()).type(TransferStepType.WITHDRAW).seq(1).bankTranId("M202612345U000000001")
                .fintechUseNum(BORROWER_FINTECH).amount(1000).requestedAt(REQUESTED_AT).build()).getId();
        Instant completedAt = withdrawal == TransferStepStatus.SUCCEEDED ? REPAID_AT : null;
        if (withdrawal != TransferStepStatus.REQUESTED) {
            inNewTransaction(() -> stepRepository.finish(stepId, withdrawal, completedAt, "SVC:trade-service"));
        }

        assertThat(get(BORROWER).pendingRepayment().withdrawnAt()).isEqualTo(completedAt);
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = {"SUCCEEDED", "FAILED"})
    void 끝난_갚기는_진행_중으로_나오지_않는다(TransferStatus status) {
        disburse(TransferStatus.SUCCEEDED);
        repay(insertInstallment(1, 1, "1", "2027-01-31", 1000, "SCHEDULED"), 1000, status);

        assertThat(get(BORROWER).pendingRepayment()).isNull();
    }

    @Test
    void 읽는_사이에_갚기가_끝나도_앞_시점의_값을_같이_준다() {
        disburse(TransferStatus.SUCCEEDED);
        long installmentId = insertInstallment(1, 1, "1", "2027-01-31", 1000, "SCHEDULED");
        Transfer repayment = repay(installmentId, 1000, TransferStatus.REQUESTED);
        // 리포지토리는 인터페이스라 callRealMethod를 못 쓴다. spy의 기본 동작이 진짜 조회다
        Answer<?> realFind = mockingDetails(transferRepository).getMockCreationSettings().getDefaultAnswer();
        doAnswer(find -> {
            inNewTransaction(() -> {
                jdbcClient.sql("update tb_rpmt_inst_d set stts_cd = 'PAID', pay_prn_amt = prn_clm_amt where sn = ?")
                        .param(installmentId).update();
                return transferRepository.settle(repayment.getId(), TransferStatus.SUCCEEDED, null, REPAID_AT,
                        "SVC:trade-service");
            });
            return realFind.answer(find);
        }).doAnswer(realFind).when(transferRepository).findPendingRepayment(CONTRACT_ID);

        InstallmentListResponse before = get(BORROWER);
        InstallmentListResponse after = get(BORROWER);

        assertThat(before.paid()).isZero();
        assertThat(before.remaining()).isEqualTo(1000);
        assertThat(before.installments()).extracting(Item::status, Item::paidAt, Item::payable)
                .containsExactly(tuple(InstallmentStatus.SCHEDULED, null, false));
        assertThat(before.pendingRepayment().transferId()).isEqualTo(repayment.getId());
        assertThat(after.paid()).isEqualTo(1000);
        assertThat(after.remaining()).isZero();
        assertThat(after.installments()).extracting(Item::status, Item::paidAt)
                .containsExactly(tuple(InstallmentStatus.PAID, REPAID_AT));
        assertThat(after.pendingRepayment()).isNull();
    }

    private InstallmentListResponse get(long userId) {
        return service.getInstallments(CONTRACT_ID, userId, false);
    }

    private void assertNotParty(long userId) {
        assertThatThrownBy(() -> get(userId)).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.NOT_PARTY));
    }

    private static void assertEmpty(InstallmentListResponse response) {
        assertThat(response).isEqualTo(new InstallmentListResponse(0, 0, 0, List.of(), null, null));
    }

    private void today(String koreanDate) {
        when(clock.instant()).thenReturn(LocalDate.parse(koreanDate).atTime(12, 0)
                .atZone(ZoneId.of("Asia/Seoul")).toInstant());
    }

    private void disburse(TransferStatus status) {
        save(TransferKind.DISBURSE, null, LENDER, BORROWER, 3000, status, DISBURSED_AT);
    }

    private Transfer repay(long installmentId, long amount, TransferStatus status) {
        return save(TransferKind.REPAY, installmentId, BORROWER, LENDER, amount, status, REPAID_AT);
    }

    private Transfer save(TransferKind kind, Long installmentId, long senderId, long receiverId, long amount,
                          TransferStatus status, Instant completedAt) {
        boolean disburse = kind == TransferKind.DISBURSE;
        serial++;
        Transfer transfer = transferRepository.save(Transfer.builder()
                .requestNo("T-TEST-" + serial).idemKey("00000000-0000-0000-0000-%012d".formatted(serial))
                .contractId(CONTRACT_ID).contractNo("L-TEST").kind(kind).installmentId(installmentId)
                .senderId(senderId).receiverId(receiverId)
                .senderName(disburse ? "가짜보냄" : "가짜받음").receiverName(disburse ? "가짜받음" : "가짜보냄")
                .senderFintechUseNum(disburse ? LENDER_FINTECH : BORROWER_FINTECH)
                .receiverFintechUseNum(disburse ? BORROWER_FINTECH : LENDER_FINTECH)
                .amount(amount).schedule(disburse ? "[{}]" : null).requestedAt(REQUESTED_AT).build());
        if (status == TransferStatus.SUCCEEDED || status == TransferStatus.FAILED) {
            inNewTransaction(() -> transferRepository.settle(transfer.getId(), status, null,
                    status == TransferStatus.SUCCEEDED ? completedAt : null, "SVC:trade-service"));
        } else if (status != TransferStatus.REQUESTED) {
            inNewTransaction(() -> transferRepository.changeStatus(transfer.getId(),
                    List.of(TransferStatus.REQUESTED), status, "SVC:trade-service"));
        }
        return transfer;
    }

    private void inNewTransaction(IntSupplier change) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        template.executeWithoutResult(tx -> assertThat(change.getAsInt()).isEqualTo(1));
    }

    private long insertInstallment(int version, int no, String label, String dueDate, long principal, String status) {
        jdbcClient.sql("""
                insert into tb_rpmt_inst_d (ctrt_sn, ctrt_ver_no, doc_no, inst_no, inst_indct_nm, dudt_ymd,
                                            prn_clm_amt, int_clm_amt, pay_prn_amt, stts_cd)
                values (?, ?, 'L-TEST', ?, ?, ?, ?, 0, ?, ?)
                """)
                .params(CONTRACT_ID, version, no, label, dueDate, principal,
                        "PAID".equals(status) ? principal : 0, status)
                .update();
        return jdbcClient.sql("select sn from tb_rpmt_inst_d where ctrt_ver_no = ? and inst_no = ?")
                .params(version, no).query(Long.class).single();
    }
}
