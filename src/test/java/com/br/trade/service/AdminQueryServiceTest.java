package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verifyNoInteractions;

import com.br.common.error.BusinessException;
import com.br.trade.HomeTestData;
import com.br.trade.client.ContractClient;
import com.br.trade.dto.admin.AdminInstallmentListResponse;
import com.br.trade.dto.admin.AdminInstallmentListResponse.Item;
import com.br.trade.dto.admin.AdminTransferResponse;
import com.br.trade.dto.installment.InstallmentListResponse;
import com.br.trade.dto.transfer.TransferStatusResponse.Status;
import com.br.trade.entity.InstallmentStatus;
import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** INT-TR-05 · 10의 값. INT-TR-06은 AdminInternalControllerTest가 본다. */
@DataJpaTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@Import({AdminQueryService.class, InstallmentQueryService.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class AdminQueryServiceTest {

    private static final long LENDER = 1L;
    private static final long BORROWER = 2L;
    private static final long CONTRACT = 10L;
    private static final Instant REQUESTED_AT = Instant.parse("2026-12-01T03:00:00Z");
    private static final Instant COMPLETED_AT = Instant.parse("2026-12-01T03:00:01Z");

    /** 기본 격리 수준을 일부러 낮춘다. MariaDB 기본값(REPEATABLE READ)이면 코드에 격리 수준이 없어도 통과한다. */
    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"))
            .withCommand("--transaction-isolation=READ-COMMITTED");

    @Autowired
    AdminQueryService service;
    @Autowired
    InstallmentQueryService installmentQueryService;
    @Autowired
    TransferRepository transferRepository;
    @MockitoSpyBean
    InstallmentRepository installmentRepository;
    @MockitoBean
    ContractClient contractClient;
    @Autowired
    PlatformTransactionManager transactionManager;
    @Autowired
    EntityManagerFactory entityManagerFactory;
    @Autowired
    JdbcClient jdbcClient;

    private HomeTestData data;

    @BeforeEach
    void setUp() {
        data = new HomeTestData(jdbcClient);
        data.clear();
    }

    @AfterEach
    void contract를_부르지_않고_로그에_이름과_핀테크이용번호가_없다(CapturedOutput output) {
        verifyNoInteractions(contractClient);
        assertThat(output.getAll()).doesNotContain(HomeTestData.NAME, HomeTestData.FINTECH);
    }

    // INT-TR-05

    @ParameterizedTest
    @CsvSource({
            "REQUESTED,   REQUESTED",
            "UNKNOWN,     CONFIRMING",
            "RETURN_HELD, CONFIRMING",
            "SUCCEEDED,   COMPLETED",
            "FAILED,      FAILED"})
    void 상태는_앱_값이고_끝난_시각은_성공한_송금에만_있다(TransferStatus status, Status shown) {
        long id = data.disburse(CONTRACT, LENDER, BORROWER, status);

        AdminTransferResponse.Item transfer = service.getTransfer(requestNo(id)).transfer();

        assertThat(transfer.status()).isEqualTo(shown);
        assertThat(transfer.failureCode()).isNull();
        assertThat(transfer.completedAt()).isEqualTo(status == TransferStatus.SUCCEEDED ? COMPLETED_AT : null);
    }

    @ParameterizedTest
    @NullSource
    @EnumSource(TransferFailureCode.class)
    void 실패_코드를_그대로_주고_끝난_시각은_null이다(TransferFailureCode code) {
        long id = data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.FAILED);
        data.failureCode(id, code);

        AdminTransferResponse.Item transfer = service.getTransfer(requestNo(id)).transfer();

        assertThat(transfer.failureCode()).isEqualTo(code);
        assertThat(transfer.completedAt()).isNull();
    }

    @Test
    void 대여_송금과_갚기를_모두_찾고_모든_칸이_맞다() {
        long disbursement = data.disburse(CONTRACT, LENDER, BORROWER);
        long repayment = data.repay(CONTRACT, data.installment(CONTRACT, 1, 1, "1", "2027-01-31", 1000, "SCHEDULED"),
                BORROWER, LENDER, 1000, TransferStatus.REQUESTED);

        assertThat(service.getTransfer(requestNo(disbursement)).transfer()).isEqualTo(new AdminTransferResponse.Item(
                disbursement, requestNo(disbursement), TransferKind.DISBURSE, 100_000, Status.COMPLETED, null,
                REQUESTED_AT, COMPLETED_AT));
        assertThat(service.getTransfer(requestNo(repayment)).transfer()).isEqualTo(new AdminTransferResponse.Item(
                repayment, requestNo(repayment), TransferKind.REPAY, 1000, Status.REQUESTED, null,
                REQUESTED_AT, null));
    }

    @Test
    void 없는_번호는_TRANSFER_NOT_FOUND다() {
        data.disburse(CONTRACT, LENDER, BORROWER);

        assertThatThrownBy(() -> service.getTransfer("T-NONE")).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(TradeErrorCode.TRANSFER_NOT_FOUND));
    }

    // INT-TR-10

    @Test
    void 예정과_갚음과_연체가_섞인_계약의_모든_칸이_맞고_API_TR_03과_같다() {
        long disbursement = data.disburse(CONTRACT, LENDER, BORROWER);
        long scheduled = installment(3, "3", "2027-03-31", 3000, "SCHEDULED");
        long paid = installment(1, "1", "2027-01-31", 1000, "PAID");
        installment(2, "2", "2027-02-28", 2000, "OVERDUE");
        long repayment = repay(paid, 1000, TransferStatus.SUCCEEDED);
        long unknown = repay(scheduled, 3000, TransferStatus.UNKNOWN);

        AdminInstallmentListResponse admin = service.getInstallments(CONTRACT);
        InstallmentListResponse member = installmentQueryService.getInstallments(CONTRACT, BORROWER, false);

        assertThat(admin).isEqualTo(new AdminInstallmentListResponse(100_000L, 1000L, 5000L, COMPLETED_AT,
                requestNo(disbursement), List.of(
                new Item("1", LocalDate.parse("2027-01-31"), 1000, COMPLETED_AT, InstallmentStatus.PAID,
                        requestNo(repayment)),
                new Item("2", LocalDate.parse("2027-02-28"), 2000, null, InstallmentStatus.OVERDUE, null),
                new Item("3", LocalDate.parse("2027-03-31"), 3000, null, InstallmentStatus.SCHEDULED,
                        requestNo(unknown)))));
        assertSameAsMember(admin, member);
    }

    @Test
    void 하나도_안_갚았으면_paid가_0이고_다_갚았으면_remaining이_0이다() {
        data.disburse(CONTRACT, LENDER, BORROWER);
        installment(1, "1", "2027-01-31", 1000, "SCHEDULED");
        data.disburse(CONTRACT + 1, LENDER, BORROWER);
        data.installment(CONTRACT + 1, 1, 1, "1", "2027-01-31", 1000, "PAID");

        AdminInstallmentListResponse unpaid = service.getInstallments(CONTRACT);
        AdminInstallmentListResponse paidOff = service.getInstallments(CONTRACT + 1);

        assertThat(unpaid.paid()).isZero();
        assertThat(unpaid.remaining()).isEqualTo(1000);
        assertThat(paidOff.paid()).isEqualTo(1000);
        assertThat(paidOff.remaining()).isZero();
    }

    @Test
    void 대체된_회차는_목록과_합에_없고_옛_회차의_번호를_새_회차로_옮기지_않는다() {
        data.disburse(CONTRACT, LENDER, BORROWER);
        long replaced = installment(1, "1", "2027-01-31", 1000, "SUPERSEDED");
        repay(replaced, 1000, TransferStatus.FAILED);
        data.installment(CONTRACT, 2, 2, "1-2", "2027-03-31", 600, "SCHEDULED");
        data.installment(CONTRACT, 2, 1, "1-1", "2027-02-28", 400, "SCHEDULED");

        AdminInstallmentListResponse admin = service.getInstallments(CONTRACT);

        assertThat(admin.paid()).isZero();
        assertThat(admin.remaining()).isEqualTo(1000);
        assertThat(admin.installments()).extracting(Item::label, Item::requestNo)
                .containsExactly(tuple("1-1", null), tuple("1-2", null));
        assertSameAsMember(admin, installmentQueryService.getInstallments(CONTRACT, LENDER, false));
    }

    @Test
    void 회차의_요청번호는_상태와_상관없이_가장_최근_갚기의_것이다() {
        data.disburse(CONTRACT, LENDER, BORROWER);
        long onlyFailed = installment(1, "1", "2027-01-31", 1000, "SCHEDULED");
        long failedThenPaid = installment(2, "2", "2027-02-28", 1000, "PAID");
        long failedThenUnknown = installment(3, "3", "2027-03-31", 1000, "SCHEDULED");
        installment(4, "4", "2027-04-30", 1000, "SCHEDULED");
        long reversed = installment(5, "5", "2027-05-31", 1000, "SCHEDULED");
        long sameTime = installment(6, "6", "2027-06-30", 1000, "SCHEDULED");
        long failed = repay(onlyFailed, 1000, TransferStatus.FAILED);
        repay(failedThenPaid, 1000, TransferStatus.FAILED);
        long succeeded = repay(failedThenPaid, 1000, TransferStatus.SUCCEEDED);
        repay(failedThenUnknown, 1000, TransferStatus.FAILED);
        long unknown = repay(failedThenUnknown, 1000, TransferStatus.UNKNOWN);
        long later = repay(reversed, 1000, TransferStatus.FAILED);
        data.requestedAt(later, REQUESTED_AT.plusSeconds(1));
        repay(reversed, 1000, TransferStatus.FAILED);
        repay(sameTime, 1000, TransferStatus.FAILED);
        long bigger = repay(sameTime, 1000, TransferStatus.FAILED);

        assertThat(service.getInstallments(CONTRACT).installments())
                .extracting(Item::label, Item::requestNo, Item::paidAt).containsExactly(
                        tuple("1", requestNo(failed), null),
                        tuple("2", requestNo(succeeded), COMPLETED_AT),
                        tuple("3", requestNo(unknown), null),
                        tuple("4", null, null),
                        tuple("5", requestNo(later), null),
                        tuple("6", requestNo(bigger), null));
    }

    @Test
    void 다른_계약의_요청번호와_회차가_섞이지_않는다() {
        long mine = data.disburse(CONTRACT, LENDER, BORROWER);
        installment(1, "1", "2027-01-31", 1000, "SCHEDULED");
        long other = data.disburse(CONTRACT + 1, LENDER, BORROWER);
        long otherRepayment = data.repay(CONTRACT + 1,
                data.installment(CONTRACT + 1, 1, 1, "7", "2027-01-31", 1000, "PAID"), BORROWER, LENDER, 1000);

        AdminInstallmentListResponse first = service.getInstallments(CONTRACT);
        AdminInstallmentListResponse second = service.getInstallments(CONTRACT + 1);

        assertThat(first.disburseRequestNo()).isEqualTo(requestNo(mine));
        assertThat(first.installments()).extracting(Item::label, Item::requestNo).containsExactly(tuple("1", null));
        assertThat(second.disburseRequestNo()).isEqualTo(requestNo(other));
        assertThat(second.installments()).extracting(Item::label, Item::requestNo)
                .containsExactly(tuple("7", requestNo(otherRepayment)));
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = "SUCCEEDED", mode = EnumSource.Mode.EXCLUDE)
    void 대여_송금이_성공하기_전이면_요청번호만_주고_회차를_조회하지_않는다(TransferStatus status) {
        long id = data.disburse(CONTRACT, LENDER, BORROWER, status);

        assertThat(service.getInstallments(CONTRACT)).isEqualTo(
                new AdminInstallmentListResponse(null, null, null, null, requestNo(id), List.of()));
        verifyNoInteractions(installmentRepository);
    }

    @Test
    void 송금_기록이_없으면_요청번호도_null이다() {
        data.disburse(CONTRACT + 1, LENDER, BORROWER);

        assertThat(service.getInstallments(CONTRACT)).isEqualTo(
                new AdminInstallmentListResponse(null, null, null, null, null, List.of()));
        verifyNoInteractions(installmentRepository);
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = {"SUCCEEDED", "REQUESTED"})
    void 실패한_뒤_다시_보낸_대여_송금은_나중_번호를_준다(TransferStatus retried) {
        data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.FAILED);
        long retry = data.disburse(CONTRACT, LENDER, BORROWER, retried);
        data.requestedAt(retry, REQUESTED_AT.plusSeconds(1));

        AdminInstallmentListResponse admin = service.getInstallments(CONTRACT);

        assertThat(admin.disburseRequestNo()).isEqualTo(requestNo(retry));
        assertThat(admin.principal()).isEqualTo(retried == TransferStatus.SUCCEEDED ? 100_000L : null);
    }

    @Test
    void 회차와_송금이_늘어도_쿼리는_두_번이다() {
        data.disburse(CONTRACT, LENDER, BORROWER);
        repay(installment(1, "1", "2027-01-31", 1000, "PAID"), 1000, TransferStatus.SUCCEEDED);
        assertThat(countQueries()).isEqualTo(2);
        for (int no = 2; no <= 5; no++) {
            repay(installment(no, "" + no, "2027-01-31", 1000, "PAID"), 1000, TransferStatus.SUCCEEDED);
        }

        assertThat(countQueries()).isEqualTo(2);
        assertThat(service.getInstallments(CONTRACT).installments()).hasSize(5);
    }

    @Test
    void 읽는_사이에_갚기가_끝나도_앞_시점의_값을_같이_준다() {
        data.disburse(CONTRACT, LENDER, BORROWER);
        long installment = installment(1, "1", "2027-01-31", 1000, "SCHEDULED");
        long repayment = repay(installment, 1000, TransferStatus.UNKNOWN);
        // 리포지토리는 인터페이스라 callRealMethod를 못 쓴다. spy의 기본 동작이 진짜 조회다
        Answer<?> realFind = mockingDetails(installmentRepository).getMockCreationSettings().getDefaultAnswer();
        doAnswer(find -> {
            completeInOtherTransaction(repayment, installment);
            return realFind.answer(find);
        }).doAnswer(realFind).when(installmentRepository)
                .findByContractIdOrderByDueDateAscContractVersionAscInstallmentNoAsc(CONTRACT);

        AdminInstallmentListResponse before = service.getInstallments(CONTRACT);
        AdminInstallmentListResponse after = service.getInstallments(CONTRACT);

        assertThat(before.paid()).isZero();
        assertThat(before.installments()).extracting(Item::status, Item::paidAt)
                .containsExactly(tuple(InstallmentStatus.SCHEDULED, null));
        assertThat(after.paid()).isEqualTo(1000);
        assertThat(after.installments()).extracting(Item::status, Item::paidAt)
                .containsExactly(tuple(InstallmentStatus.PAID, COMPLETED_AT));
    }

    private static void assertSameAsMember(AdminInstallmentListResponse admin, InstallmentListResponse member) {
        assertThat(admin.principal()).isEqualTo(member.principal());
        assertThat(admin.paid()).isEqualTo(member.paid());
        assertThat(admin.remaining()).isEqualTo(member.remaining());
        assertThat(admin.disbursedAt()).isEqualTo(member.disbursedAt());
        assertThat(admin.installments())
                .extracting(Item::label, Item::dueDate, Item::amount, Item::paidAt, Item::status)
                .containsExactlyElementsOf(member.installments().stream().map(row -> tuple(
                        row.label(), row.dueDate(), row.amount(), row.paidAt(), row.status())).toList());
    }

    private long installment(int no, String label, String dueDate, long amount, String status) {
        return data.installment(CONTRACT, 1, no, label, dueDate, amount, status);
    }

    private long repay(long installmentId, long amount, TransferStatus status) {
        return data.repay(CONTRACT, installmentId, BORROWER, LENDER, amount, status);
    }

    private long countQueries() {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        service.getInstallments(CONTRACT);
        return statistics.getPrepareStatementCount();
    }

    private void completeInOtherTransaction(long transferId, long installmentId) {
        TransactionTemplate other = new TransactionTemplate(transactionManager);
        other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        other.executeWithoutResult(tx -> {
            jdbcClient.sql("update tb_rmt_t set stts_cd = 'SUCCEEDED', cmptn_dt = '2026-12-01 03:00:01' where sn = ?")
                    .param(transferId).update();
            jdbcClient.sql("update tb_rpmt_inst_d set stts_cd = 'PAID', pay_prn_amt = prn_clm_amt where sn = ?")
                    .param(installmentId).update();
        });
    }

    private String requestNo(long transferId) {
        return transferRepository.findById(transferId).orElseThrow().getRequestNo();
    }
}
