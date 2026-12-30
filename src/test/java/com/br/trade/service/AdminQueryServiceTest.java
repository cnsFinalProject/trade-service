package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.br.common.error.BusinessException;
import com.br.trade.HomeTestData;
import com.br.trade.dto.admin.AdminTransferResponse;
import com.br.trade.dto.transfer.TransferStatusResponse.Status;
import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import com.br.trade.repository.TransferRepository;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** INT-TR-05의 값. INT-TR-06은 AdminInternalControllerTest가 본다. */
@DataJpaTest
@Import(AdminQueryService.class)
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

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    AdminQueryService service;
    @Autowired
    TransferRepository transferRepository;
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

    private String requestNo(long transferId) {
        return transferRepository.findById(transferId).orElseThrow().getRequestNo();
    }
}
