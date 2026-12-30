package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verifyNoInteractions;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.error.ErrorCode;
import com.br.trade.HomeTestData;
import com.br.trade.dto.transfer.TransferRecordResponse;
import com.br.trade.dto.transfer.TransferStatusResponse;
import com.br.trade.dto.transfer.TransferStatusResponse.NextAction;
import com.br.trade.dto.transfer.TransferStatusResponse.Status;
import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStepStatus;
import com.br.trade.entity.TransferStepType;
import com.br.trade.repository.TransferStepRepository;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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

/** API-TR-05 · 06 · 13의 값. 계약 10의 대여 송금은 LENDER가 보내고 갚기는 BORROWER가 보낸다. */
@DataJpaTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@Import(TransferQueryService.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class TransferQueryServiceTest {

    private static final long LENDER = 1L;
    private static final long BORROWER = 2L;
    private static final long STRANGER = 3L;
    private static final long CONTRACT = 10L;
    private static final Instant REQUESTED_AT = Instant.parse("2026-12-01T03:00:00Z");
    private static final Instant WITHDRAWN_AT = Instant.parse("2026-12-01T03:00:00.500Z");
    private static final Instant COMPLETED_AT = Instant.parse("2026-12-01T03:00:01Z");

    /** 기본 격리 수준을 일부러 낮춘다. MariaDB 기본값(REPEATABLE READ)이면 코드에 격리 수준이 없어도 통과한다. */
    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"))
            .withCommand("--transaction-isolation=READ-COMMITTED");

    @Autowired
    TransferQueryService service;
    @MockitoSpyBean
    TransferStepRepository stepRepository;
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
    void 로그에_이름과_핀테크이용번호가_없다(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(HomeTestData.NAME, HomeTestData.FINTECH);
    }

    @ParameterizedTest
    @CsvSource({
            "REQUESTED,   REQUESTED,  WAIT,  WAIT",
            "UNKNOWN,     CONFIRMING, WAIT,  WAIT",
            "RETURN_HELD, CONFIRMING, WAIT,  WAIT",
            "SUCCEEDED,   COMPLETED,  NONE,  NONE",
            "FAILED,      FAILED,     RETRY, NONE"})
    void 상태와_다음_할_일이_보는_사람에_맞다(TransferStatus status, Status shown, NextAction sender, NextAction receiver) {
        long id = data.disburse(CONTRACT, LENDER, BORROWER, status);

        TransferStatusResponse sent = service.getTransfer(id, LENDER);
        TransferStatusResponse received = service.getTransfer(id, BORROWER);

        assertThat(sent.status()).isEqualTo(received.status()).isEqualTo(shown);
        assertThat(sent.nextAction()).isEqualTo(sender);
        assertThat(received.nextAction()).isEqualTo(receiver);
        assertThat(sent.failureCode()).isNull();
        assertThat(sent.failureMessage() != null).isEqualTo(status == TransferStatus.FAILED);
        assertThat(received.failureCode()).isNull();
        assertThat(received.failureMessage()).isNull();
        assertThat(sent.depositedAt()).isEqualTo(received.depositedAt())
                .isEqualTo(status == TransferStatus.SUCCEEDED ? COMPLETED_AT : null);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "null", value = {
            "INSUFFICIENT_BALANCE | 주계좌 잔액이 부족해요. 빠져나간 돈은 없어요.",
            "DAILY_LIMIT_EXCEEDED | 하루에 보낼 수 있는 1,000만 원을 넘었어요. 빠져나간 돈은 없어요.",
            "BANK_MAINTENANCE | 은행 점검 시간이라 보내지 못했어요. 빠져나간 돈은 없어요.",
            "ACCOUNT_SUSPENDED | 주계좌가 정지돼 보낼 수 없어요. 빠져나간 돈은 없어요.",
            "ACCOUNT_CLOSED | 주계좌가 해지돼 보낼 수 없어요. 빠져나간 돈은 없어요.",
            "SAME_ACCOUNT | 보내는 계좌와 받는 계좌가 같아 보낼 수 없어요. 빠져나간 돈은 없어요.",
            "DEPOSIT_REJECTED_RETURNED | 상대 주계좌에 들어가지 않아 내 주계좌로 돌려드렸어요.",
            "null | 은행에서 처리되지 않아 보내지 못했어요. 빠져나간 돈은 없어요. 잠시 뒤에 다시 시도해 주세요."})
    void 실패_이유는_보낸_사람에게만_문장과_함께_준다(TransferFailureCode code, String message) {
        long id = data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.FAILED);
        data.failureCode(id, code);

        TransferStatusResponse sent = service.getTransfer(id, LENDER);
        TransferStatusResponse received = service.getTransfer(id, BORROWER);

        assertThat(sent.failureCode()).isEqualTo(code);
        assertThat(sent.failureMessage()).isEqualTo(message);
        assertThat(received.failureCode()).isNull();
        assertThat(received.failureMessage()).isNull();
    }

    @Test
    void 돌려준_송금은_나간_시각만_있고_들어간_시각은_없다() {
        long id = data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.FAILED);
        data.failureCode(id, TransferFailureCode.DEPOSIT_REJECTED_RETURNED);
        data.step(id, TransferStepType.WITHDRAW, TransferStepStatus.SUCCEEDED, WITHDRAWN_AT);
        data.step(id, TransferStepType.DEPOSIT, TransferStepStatus.REJECTED, null);
        data.step(id, TransferStepType.RETURN, TransferStepStatus.SUCCEEDED, COMPLETED_AT);

        for (long userId : new long[] {LENDER, BORROWER}) {
            assertThat(service.getTransfer(id, userId).withdrawnAt()).isEqualTo(WITHDRAWN_AT);
            assertThat(service.getTransfer(id, userId).depositedAt()).isNull();
        }
    }

    @ParameterizedTest
    @NullSource
    @EnumSource(TransferStepStatus.class)
    void 나간_시각은_출금이_성공한_뒤에만_있다(TransferStepStatus withdrawal) {
        long id = data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.REQUESTED);
        Instant withdrawnAt = withdrawal == TransferStepStatus.SUCCEEDED ? WITHDRAWN_AT : null;
        if (withdrawal != null) {
            data.step(id, TransferStepType.WITHDRAW, withdrawal, withdrawnAt);
        }
        if (withdrawnAt != null) {
            data.step(id, TransferStepType.DEPOSIT, TransferStepStatus.REQUESTED, null);
        }

        assertThat(service.getTransfer(id, LENDER).withdrawnAt()).isEqualTo(withdrawnAt);
    }

    @Test
    void 대여_송금과_갚기의_모든_칸이_맞고_요청번호로_찾아도_같다() {
        long disbursement = data.disburse(CONTRACT, LENDER, BORROWER);
        data.step(disbursement, TransferStepType.WITHDRAW, TransferStepStatus.SUCCEEDED, WITHDRAWN_AT);
        long installment = data.installment(CONTRACT, 1, 1, "1", "2027-01-31", 1000, "SCHEDULED");
        long repayment = data.repay(CONTRACT, installment, BORROWER, LENDER, 1000, TransferStatus.REQUESTED);

        TransferStatusResponse lent = service.getTransfer(disbursement, LENDER);
        TransferStatusResponse repaid = service.getTransfer(repayment, BORROWER);

        assertThat(lent).isEqualTo(new TransferStatusResponse(disbursement, lent.transferNo(), TransferKind.DISBURSE,
                CONTRACT, null, 100_000, Status.COMPLETED, null, null, NextAction.NONE,
                REQUESTED_AT, WITHDRAWN_AT, COMPLETED_AT));
        assertThat(repaid).isEqualTo(new TransferStatusResponse(repayment, repaid.transferNo(), TransferKind.REPAY,
                CONTRACT, installment, 1000, Status.REQUESTED, null, null, NextAction.WAIT, REQUESTED_AT, null, null));
        assertThat(service.getTransferByRequestNo(lent.transferNo(), LENDER)).isEqualTo(lent);
        assertThat(service.getTransferByRequestNo(repaid.transferNo(), BORROWER)).isEqualTo(repaid);
    }

    @Test
    void 없는_송금과_남의_송금은_거절한다() {
        long id = data.disburse(CONTRACT, LENDER, BORROWER);
        String requestNo = service.getTransfer(id, LENDER).transferNo();

        assertRejected(() -> service.getTransfer(id + 1, LENDER), TradeErrorCode.TRANSFER_NOT_FOUND);
        assertRejected(() -> service.getTransferByRequestNo("T-NONE", LENDER), TradeErrorCode.TRANSFER_NOT_FOUND);
        assertRejected(() -> service.getTransfer(id, STRANGER), CommonErrorCode.NOT_PARTY);
        assertRejected(() -> service.getTransferByRequestNo(requestNo, STRANGER), CommonErrorCode.NOT_PARTY);
    }

    @Test
    void 읽는_사이에_송금이_끝나도_앞_시점의_값을_같이_준다() {
        long id = data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.REQUESTED);
        data.step(id, TransferStepType.WITHDRAW, TransferStepStatus.REQUESTED, null);
        // 리포지토리는 인터페이스라 callRealMethod를 못 쓴다. spy의 기본 동작이 진짜 조회다
        Answer<?> realFind = mockingDetails(stepRepository).getMockCreationSettings().getDefaultAnswer();
        doAnswer(find -> {
            completeInOtherTransaction(id);
            return realFind.answer(find);
        }).doAnswer(realFind).when(stepRepository).findSucceededWithdrawal(id);

        TransferStatusResponse before = service.getTransfer(id, LENDER);
        TransferStatusResponse after = service.getTransfer(id, LENDER);

        assertThat(before.status()).isEqualTo(Status.REQUESTED);
        assertThat(before.withdrawnAt()).isNull();
        assertThat(after.status()).isEqualTo(Status.COMPLETED);
        assertThat(after.withdrawnAt()).isEqualTo(WITHDRAWN_AT);
    }

    // API-TR-06

    @Test
    void 송금_기록이_없으면_누구에게나_빈_목록이고_단계를_조회하지_않는다() {
        data.disburse(CONTRACT + 1, LENDER, BORROWER);

        for (long userId : new long[] {LENDER, BORROWER, STRANGER}) {
            assertThat(records(userId)).isEmpty();
        }
        verifyNoInteractions(stepRepository);
    }

    @ParameterizedTest
    @EnumSource(TransferStatus.class)
    void 송금_기록이_있으면_상태와_상관없이_남은_거절한다(TransferStatus status) {
        data.disburse(CONTRACT, LENDER, BORROWER, status);

        assertRejected(() -> records(STRANGER), CommonErrorCode.NOT_PARTY);
    }

    @Test
    void 실패한_대여_송금만_있으면_받는_사람은_거절이_아니라_빈_목록이다() {
        long id = data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.FAILED);

        assertThat(records(LENDER)).extracting(TransferRecordResponse::transferId).containsExactly(id);
        assertThat(records(BORROWER)).isEmpty();
    }

    @Test
    void 실패하고_돌려준_뒤_성공하면_받는_사람은_성공한_것만_본다() {
        long failed = data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.FAILED);
        data.failureCode(failed, TransferFailureCode.INSUFFICIENT_BALANCE);
        long returned = data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.FAILED);
        data.failureCode(returned, TransferFailureCode.DEPOSIT_REJECTED_RETURNED);
        data.step(returned, TransferStepType.WITHDRAW, TransferStepStatus.SUCCEEDED, WITHDRAWN_AT);
        data.step(returned, TransferStepType.RETURN, TransferStepStatus.SUCCEEDED, COMPLETED_AT);
        long succeeded = data.disburse(CONTRACT, LENDER, BORROWER);
        data.step(succeeded, TransferStepType.WITHDRAW, TransferStepStatus.SUCCEEDED, WITHDRAWN_AT);
        data.step(succeeded, TransferStepType.DEPOSIT, TransferStepStatus.SUCCEEDED, COMPLETED_AT);

        assertThat(records(LENDER)).extracting(TransferRecordResponse::transferId, TransferRecordResponse::status,
                TransferRecordResponse::withdrawnAt, TransferRecordResponse::depositedAt,
                TransferRecordResponse::returned).containsExactly(
                tuple(failed, Status.FAILED, null, null, false),
                tuple(returned, Status.FAILED, WITHDRAWN_AT, null, true),
                tuple(succeeded, Status.COMPLETED, WITHDRAWN_AT, COMPLETED_AT, false));
        assertThat(records(BORROWER)).extracting(TransferRecordResponse::transferId).containsExactly(succeeded);
    }

    @Test
    void 실패한_갚기는_빌린_사람에게만_나온다() {
        long disbursement = data.disburse(CONTRACT, LENDER, BORROWER);
        long repayment = data.repay(CONTRACT, data.installment(CONTRACT, 1, 1, "1", "2027-01-31", 1000, "SCHEDULED"),
                BORROWER, LENDER, 1000, TransferStatus.FAILED);

        assertThat(records(BORROWER)).extracting(TransferRecordResponse::transferId)
                .containsExactly(disbursement, repayment);
        assertThat(records(LENDER)).extracting(TransferRecordResponse::transferId).containsExactly(disbursement);
    }

    @ParameterizedTest
    @CsvSource({"REQUESTED, REQUESTED", "UNKNOWN, CONFIRMING", "RETURN_HELD, CONFIRMING"})
    void 결과가_정해지지_않은_송금은_두_사람_모두에게_나온다(TransferStatus status, Status shown) {
        data.disburse(CONTRACT, LENDER, BORROWER, status);

        for (long userId : new long[] {LENDER, BORROWER}) {
            assertThat(records(userId)).extracting(TransferRecordResponse::status, TransferRecordResponse::returned)
                    .containsExactly(tuple(shown, false));
        }
    }

    @Test
    void 요청한_순서이고_시각이_같으면_번호_순서이며_다른_계약은_섞이지_않는다() {
        long last = data.disburse(CONTRACT, LENDER, BORROWER);
        data.requestedAt(last, REQUESTED_AT.plusSeconds(1));
        long second = data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.FAILED);
        long third = data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.FAILED);
        long first = data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.FAILED);
        data.requestedAt(first, REQUESTED_AT.minusSeconds(1));
        data.disburse(CONTRACT + 1, LENDER, BORROWER);

        assertThat(records(LENDER)).extracting(TransferRecordResponse::transferId)
                .containsExactly(first, second, third, last);
    }

    @Test
    void 보낸_곳과_받은_곳은_보는_사람에_맞게_나오고_글자로_바꾸면_이름이_없다() {
        data.disburse(CONTRACT, LENDER, BORROWER);
        data.repay(CONTRACT, data.installment(CONTRACT, 1, 1, "1", "2027-01-31", 1000, "PAID"), BORROWER, LENDER, 1000);
        String mine = "내 주계좌";
        String lender = HomeTestData.NAME + LENDER + "님 주계좌";
        String borrower = HomeTestData.NAME + BORROWER + "님 주계좌";

        assertThat(records(LENDER)).extracting(TransferRecordResponse::kind, TransferRecordResponse::fromLabel,
                TransferRecordResponse::toLabel).containsExactly(
                tuple(TransferKind.DISBURSE, mine, borrower), tuple(TransferKind.REPAY, borrower, mine));
        assertThat(records(BORROWER)).extracting(TransferRecordResponse::kind, TransferRecordResponse::fromLabel,
                TransferRecordResponse::toLabel).containsExactly(
                tuple(TransferKind.DISBURSE, lender, mine), tuple(TransferKind.REPAY, mine, lender));
        assertThat(service.getTransfers(CONTRACT, LENDER).toString()).contains("transferId=")
                .doesNotContain(HomeTestData.NAME);
    }

    @Test
    void 송금이_늘어도_쿼리_수가_같다() {
        addRepayment(1);
        long queriesOfOne = countQueries(() -> records(LENDER));
        for (int no = 2; no <= 5; no++) {
            addRepayment(no);
        }

        assertThat(records(LENDER)).hasSize(5)
                .extracting(TransferRecordResponse::withdrawnAt).containsOnly(WITHDRAWN_AT);
        assertThat(countQueries(() -> records(LENDER))).isEqualTo(queriesOfOne).isEqualTo(2);
    }

    @Test
    void 내역도_읽는_사이에_송금이_끝나면_앞_시점의_값을_준다() {
        long id = data.disburse(CONTRACT, LENDER, BORROWER, TransferStatus.REQUESTED);
        data.step(id, TransferStepType.WITHDRAW, TransferStepStatus.REQUESTED, null);
        Answer<?> realFind = mockingDetails(stepRepository).getMockCreationSettings().getDefaultAnswer();
        doAnswer(find -> {
            completeInOtherTransaction(id);
            return realFind.answer(find);
        }).doAnswer(realFind).when(stepRepository)
                .findByTransferIdInAndStatus(List.of(id), TransferStepStatus.SUCCEEDED);

        assertThat(records(LENDER)).extracting(TransferRecordResponse::status, TransferRecordResponse::withdrawnAt)
                .containsExactly(tuple(Status.REQUESTED, null));
        assertThat(records(LENDER)).extracting(TransferRecordResponse::status, TransferRecordResponse::withdrawnAt)
                .containsExactly(tuple(Status.COMPLETED, WITHDRAWN_AT));
    }

    private List<TransferRecordResponse> records(long userId) {
        return service.getTransfers(CONTRACT, userId).items();
    }

    private void addRepayment(int no) {
        long id = data.repay(CONTRACT, data.installment(CONTRACT, 1, no, "" + no, "2027-01-31", 1000, "PAID"),
                BORROWER, LENDER, 1000);
        data.step(id, TransferStepType.WITHDRAW, TransferStepStatus.SUCCEEDED, WITHDRAWN_AT);
    }

    private long countQueries(Runnable read) {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        read.run();
        return statistics.getPrepareStatementCount();
    }

    private void completeInOtherTransaction(long transferId) {
        TransactionTemplate other = new TransactionTemplate(transactionManager);
        other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        other.executeWithoutResult(tx -> {
            jdbcClient.sql("""
                    update tb_rmt_stp_d set stts_cd = 'SUCCEEDED', cmptn_dt = '2026-12-01 03:00:00.500' where rmt_sn = ?
                    """).param(transferId).update();
            jdbcClient.sql("update tb_rmt_t set stts_cd = 'SUCCEEDED', cmptn_dt = '2026-12-01 03:00:01' where sn = ?")
                    .param(transferId).update();
        });
    }

    private static void assertRejected(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }
}
