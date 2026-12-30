package com.br.trade.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.trade.HomeTestData;
import com.br.trade.entity.Installment;
import com.br.trade.entity.InstallmentStatus;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferStatus;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** 홈(API-TR-01 · 02)이 쓰는 두 쿼리. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
class HomeQueryRepositoryTest {

    private static final long ME = 1L;
    private static final long OTHER = 2L;

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    TransferRepository transferRepository;
    @Autowired
    InstallmentRepository installmentRepository;
    @Autowired
    JdbcClient jdbcClient;

    private HomeTestData data;

    @BeforeEach
    void setUp() {
        data = new HomeTestData(jdbcClient);
    }

    @Test
    void 내가_보냈거나_받은_대여_송금만_계약_순서로_나온다() {
        data.disburse(30, ME, OTHER);
        data.disburse(20, OTHER, ME);
        data.disburse(10, OTHER, 3);

        assertThat(transferRepository.findSucceededDisbursements(ME)).extracting(Transfer::getContractId)
                .containsExactly(20L, 30L);
        assertThat(transferRepository.findSucceededDisbursements(4)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = "SUCCEEDED", mode = EnumSource.Mode.EXCLUDE)
    void 성공하지_않은_대여_송금은_안_나온다(TransferStatus status) {
        data.disburse(10, ME, OTHER, status);

        assertThat(transferRepository.findSucceededDisbursements(ME)).isEmpty();
        assertThat(transferRepository.findSucceededDisbursements(OTHER)).isEmpty();
    }

    @Test
    void 실패한_뒤_다시_보낸_계약과_갚기가_있는_계약도_한_번만_나온다() {
        data.disburse(10, ME, OTHER, TransferStatus.FAILED);
        data.disburse(10, ME, OTHER);
        data.repay(10, data.installment(10, 1, 1, "1", "2027-01-31", 1000, "PAID"), OTHER, ME, 1000);

        assertThat(transferRepository.findSucceededDisbursements(ME)).singleElement()
                .satisfies(transfer -> assertThat(transfer.getStatus()).isEqualTo(TransferStatus.SUCCEEDED));
        assertThat(transferRepository.findSucceededDisbursements(OTHER)).hasSize(1);
    }

    @Test
    void 회차는_계약마다_상환일_버전_회차_번호_순서이고_대체된_것과_다른_계약은_빠진다() {
        long later = data.installment(20, 1, 1, "1", "2027-01-01", 1000, "SCHEDULED");
        long third = data.installment(10, 2, 2, "3", "2027-02-28", 1000, "SCHEDULED");
        long second = data.installment(10, 2, 1, "2", "2027-02-28", 1000, "OVERDUE");
        long first = data.installment(10, 1, 3, "1", "2027-02-28", 1000, "PAID");
        long earliest = data.installment(10, 2, 3, "4", "2027-02-10", 1000, "SCHEDULED");
        data.installment(10, 1, 1, "2-1", "2027-01-31", 1000, "SUPERSEDED");
        data.installment(30, 1, 1, "1", "2027-01-31", 1000, "SCHEDULED");

        assertThat(installmentRepository
                .findByContractIdInAndStatusNotOrderByContractIdAscDueDateAscContractVersionAscInstallmentNoAsc(
                        List.of(20L, 10L), InstallmentStatus.SUPERSEDED))
                .extracting(Installment::getId).containsExactly(earliest, first, second, third, later);
    }
}
