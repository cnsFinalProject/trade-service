package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.trade.HomeTestData;
import com.br.trade.client.ContractClient;
import com.br.trade.dto.home.SummaryResponse;
import com.br.trade.dto.home.SummaryResponse.Contract;
import com.br.trade.dto.home.SummaryResponse.Role;
import com.br.trade.entity.InstallmentStatus;
import com.br.trade.entity.TransferStatus;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferStepRepository;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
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

/** API-TR-01 · 02의 값. 계약 10은 내가 빌려준 것, 20은 빌린 것으로 쓴다. */
@DataJpaTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class HomeQueryServiceTest {

    private static final long ME = 1L;
    private static final long PEER = 2L;
    private static final long STRANGER = 3L;
    private static final long LENT = 10L;
    private static final long BORROWED = 20L;

    /** 기본 격리 수준을 일부러 낮춘다. MariaDB 기본값(REPEATABLE READ)이면 코드에 격리 수준이 없어도 통과한다. */
    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"))
            .withCommand("--transaction-isolation=READ-COMMITTED");

    /** @Transactional이 걸리게 빈으로 만든다. */
    @TestConfiguration
    static class Config {

        @Bean
        Clock clock() {
            return mock(Clock.class);
        }

        @Bean
        HomeQueryService homeQueryService(TransferRepository transferRepository,
                                          InstallmentRepository installmentRepository, Clock clock) {
            return new HomeQueryService(transferRepository, installmentRepository, clock);
        }
    }

    @Autowired
    HomeQueryService service;
    @Autowired
    Clock clock;
    @Autowired
    TransferRepository transferRepository;
    @MockitoSpyBean
    InstallmentRepository installmentRepository;
    @Autowired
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
        today("2027-01-20");
    }

    @AfterEach
    void 로그에_이름과_핀테크이용번호가_없다(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(HomeTestData.NAME, HomeTestData.FINTECH);
    }

    // 대상 계약

    @Test
    void 약속이_없으면_0과_빈_목록이고_회차를_조회하지_않는다() {
        data.disburse(LENT, PEER, STRANGER);
        data.installment(LENT, 1, 1, "1", "2027-01-31", 1000, "SCHEDULED");

        assertThat(summary(ME)).isEqualTo(new SummaryResponse(0, 0, List.of()));
        verifyNoInteractions(installmentRepository);
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = "SUCCEEDED", mode = EnumSource.Mode.EXCLUDE)
    void 성공하지_않은_대여_송금만_있는_계약은_안_나온다(TransferStatus status) {
        data.disburse(LENT, ME, PEER, status);

        assertThat(summary(ME).contracts()).isEmpty();
        assertThat(summary(PEER).contracts()).isEmpty();
    }

    @Test
    void 실패한_뒤_다시_보내_성공한_계약은_한_번만_나온다() {
        data.disburse(LENT, ME, PEER, TransferStatus.FAILED);
        data.disburse(LENT, ME, PEER);
        data.installment(LENT, 1, 1, "1", "2027-01-31", 1000, "SCHEDULED");

        assertThat(summary(ME).contracts()).hasSize(1);
        assertThat(summary(ME).toReceive()).isEqualTo(1000);
    }

    @Test
    void 계약이_늘어도_쿼리_수가_같다() {
        addContract(1);
        long summaryOfOne = countQueries(() -> summary(ME));
        for (int contractId = 2; contractId <= 5; contractId++) {
            addContract(contractId);
        }

        assertThat(summary(ME).contracts()).hasSize(5);
        assertThat(countQueries(() -> summary(ME))).isEqualTo(summaryOfOne).isEqualTo(2);
    }

    // API-TR-01

    @Test
    void 빌려준_계약과_빌린_계약을_나눠_더하고_상대에게는_반대로_나온다() {
        data.disburse(BORROWED, PEER, ME);
        data.installment(BORROWED, 1, 1, "1", "2027-01-31", 500, "SCHEDULED");
        data.disburse(LENT, ME, PEER);
        data.installment(LENT, 1, 1, "1", "2027-01-31", 1000, "SCHEDULED");
        data.installment(LENT, 1, 2, "2", "2027-02-28", 2000, "SCHEDULED");

        SummaryResponse mine = summary(ME);
        SummaryResponse peers = summary(PEER);

        assertThat(mine.toReceive()).isEqualTo(peers.toRepay()).isEqualTo(3000);
        assertThat(mine.toRepay()).isEqualTo(peers.toReceive()).isEqualTo(500);
        assertThat(mine.contracts()).extracting(Contract::contractId, Contract::myRole, Contract::remaining)
                .containsExactly(tuple(LENT, Role.LENDER, 3000L), tuple(BORROWED, Role.BORROWER, 500L));
        assertThat(peers.contracts()).extracting(Contract::contractId, Contract::myRole)
                .containsExactly(tuple(LENT, Role.BORROWER), tuple(BORROWED, Role.LENDER));
    }

    @Test
    void 여러_상태가_섞인_계약의_값이_맞고_남은_돈은_API_TR_03과_같다() {
        data.disburse(LENT, ME, PEER);
        long scheduled = data.installment(LENT, 2, 2, "2-2", "2027-02-28", 1500, "SCHEDULED");
        long overdue = data.installment(LENT, 2, 1, "2-1", "2027-01-10", 500, "OVERDUE");
        data.installment(LENT, 1, 2, "2", "2027-01-09", 2000, "SUPERSEDED");
        long paid = data.installment(LENT, 1, 1, "1", "2027-01-05", 1000, "PAID");

        assertThat(summary(ME)).isEqualTo(new SummaryResponse(2000, 0, List.of(new Contract(
                LENT, Role.LENDER, 2000, LocalDate.parse("2027-01-10"), 500L, true, 10, List.of(
                new SummaryResponse.Item(paid, "1", LocalDate.parse("2027-01-05"), 1000, InstallmentStatus.PAID),
                new SummaryResponse.Item(overdue, "2-1", LocalDate.parse("2027-01-10"), 500, InstallmentStatus.OVERDUE),
                new SummaryResponse.Item(scheduled, "2-2", LocalDate.parse("2027-02-28"), 1500,
                        InstallmentStatus.SCHEDULED))))));
        ContractClient contractClient = mock(ContractClient.class);
        assertThat(new InstallmentQueryService(installmentRepository, transferRepository, stepRepository,
                contractClient, transactionManager, clock).getInstallments(LENT, ME, false).remaining())
                .isEqualTo(2000);
        verifyNoInteractions(contractClient);
    }

    @Test
    void 뒤_회차를_먼저_갚으면_다음_상환일은_앞의_안_갚은_회차다() {
        data.disburse(BORROWED, PEER, ME);
        data.installment(BORROWED, 1, 1, "1", "2027-01-31", 1000, "SCHEDULED");
        data.installment(BORROWED, 1, 2, "2", "2027-02-28", 2000, "PAID");
        data.installment(BORROWED, 1, 3, "3", "2027-03-31", 3000, "SCHEDULED");

        assertThat(onlyContract()).extracting(Contract::nextDueDate, Contract::nextAmount, Contract::remaining)
                .containsExactly(LocalDate.parse("2027-01-31"), 1000L, 4000L);
    }

    @Test
    void 일정을_바꾼_계약은_갚은_옛_회차_뒤에_새_일정이_이어진다() {
        data.disburse(BORROWED, PEER, ME);
        data.installment(BORROWED, 2, 1, "2-1", "2027-02-28", 500, "SCHEDULED");
        data.installment(BORROWED, 2, 2, "2-2", "2027-03-31", 600, "SCHEDULED");
        data.installment(BORROWED, 1, 1, "1", "2027-01-15", 1000, "PAID");
        data.installment(BORROWED, 1, 2, "2", "2027-01-31", 1100, "SUPERSEDED");

        Contract contract = onlyContract();
        assertThat(contract.installments()).extracting(SummaryResponse.Item::label).containsExactly("1", "2-1", "2-2");
        assertThat(contract.nextDueDate()).isEqualTo("2027-02-28");
        assertThat(contract.nextAmount()).isEqualTo(500);
    }

    @Test
    void 연체가_둘이면_더_오래된_쪽의_일수다() {
        data.disburse(BORROWED, PEER, ME);
        data.installment(BORROWED, 1, 1, "1", "2026-12-31", 1000, "OVERDUE");
        data.installment(BORROWED, 1, 2, "2", "2027-01-15", 1000, "OVERDUE");

        assertThat(onlyContract().overdueDays()).isEqualTo(20);
    }

    @ParameterizedTest
    @CsvSource({"2027-01-31T14:59:59.999Z, 1", "2027-01-31T15:00:00Z, 2"})
    void 연체_일수는_한국_자정에_늘어난다(String now, long days) {
        when(clock.instant()).thenReturn(Instant.parse(now));
        data.disburse(BORROWED, PEER, ME);
        data.installment(BORROWED, 1, 1, "1", "2027-01-30", 1000, "OVERDUE");

        assertThat(onlyContract().overdueDays()).isEqualTo(days);
    }

    @Test
    void 상환일이_지났어도_SCHEDULED면_연체가_아니다() {
        data.disburse(BORROWED, PEER, ME);
        data.installment(BORROWED, 1, 1, "1", "2027-01-10", 1000, "SCHEDULED");

        assertThat(onlyContract()).extracting(Contract::overdue, Contract::overdueDays, Contract::nextDueDate)
                .containsExactly(false, 0L, LocalDate.parse("2027-01-10"));
    }

    @Test
    void 완납한_계약은_달라고_할_때만_남은_돈_0으로_나온다() {
        data.disburse(LENT, ME, PEER);
        data.installment(LENT, 1, 1, "1", "2026-12-31", 1000, "PAID");
        data.installment(LENT, 1, 2, "2", "2027-01-10", 1000, "PAID");
        data.disburse(11, ME, PEER);
        data.installment(11, 1, 1, "1", "2027-01-31", 700, "SCHEDULED");

        SummaryResponse active = service.getSummary(ME, false);
        SummaryResponse all = service.getSummary(ME, true);

        assertThat(active.contracts()).extracting(Contract::contractId).containsExactly(11L);
        assertThat(all.contracts()).extracting(Contract::contractId).containsExactly(LENT, 11L);
        assertThat(all.contracts().getFirst()).satisfies(completed -> {
            assertThat(completed.remaining()).isZero();
            assertThat(completed.nextDueDate()).isNull();
            assertThat(completed.nextAmount()).isNull();
            assertThat(completed.overdue()).isFalse();
            assertThat(completed.installments()).hasSize(2)
                    .allSatisfy(row -> assertThat(row.status()).isEqualTo(InstallmentStatus.PAID));
        });
        assertThat(List.of(active, all)).allSatisfy(response -> {
            assertThat(response.toReceive()).isEqualTo(700);
            assertThat(response.toRepay()).isZero();
        });
    }

    @Test
    void 읽는_사이에_갚기가_끝나도_앞_시점의_값을_같이_준다() {
        data.disburse(LENT, ME, PEER);
        long id = data.installment(LENT, 1, 1, "1", "2027-01-31", 1000, "SCHEDULED");
        payBeforeInstallmentsAreRead(id);

        SummaryResponse before = summary(ME);
        SummaryResponse after = summary(ME);

        assertThat(before.toReceive()).isEqualTo(1000);
        assertThat(before.contracts()).singleElement().satisfies(contract -> assertThat(contract.installments())
                .extracting(SummaryResponse.Item::status).containsExactly(InstallmentStatus.SCHEDULED));
        assertThat(after).isEqualTo(new SummaryResponse(0, 0, List.of()));
    }

    private SummaryResponse summary(long userId) {
        return service.getSummary(userId, false);
    }

    private Contract onlyContract() {
        assertThat(summary(ME).contracts()).hasSize(1);
        return summary(ME).contracts().getFirst();
    }

    private void addContract(long contractId) {
        data.disburse(contractId, ME, PEER);
        data.installment(contractId, 1, 1, "1", "2027-01-10", 1000, "OVERDUE");
        data.installment(contractId, 1, 2, "2", "2027-01-31", 1000, "SCHEDULED");
    }

    private long countQueries(Runnable read) {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        read.run();
        return statistics.getPrepareStatementCount();
    }

    /** 다음 한 번, 송금을 읽은 뒤 회차를 읽기 직전에 다른 트랜잭션이 회차를 PAID로 바꾼다. */
    private void payBeforeInstallmentsAreRead(long installmentId) {
        // 리포지토리는 인터페이스라 callRealMethod를 못 쓴다. spy의 기본 동작이 진짜 조회다
        Answer<?> realFind = mockingDetails(installmentRepository).getMockCreationSettings().getDefaultAnswer();
        doAnswer(find -> {
            TransactionTemplate other = new TransactionTemplate(transactionManager);
            other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            other.executeWithoutResult(tx -> jdbcClient
                    .sql("update tb_rpmt_inst_d set stts_cd = 'PAID', pay_prn_amt = prn_clm_amt where sn = ?")
                    .param(installmentId).update());
            return realFind.answer(find);
        }).doAnswer(realFind).when(installmentRepository)
                .findByContractIdInAndStatusNotOrderByContractIdAscDueDateAscContractVersionAscInstallmentNoAsc(
                        List.of(LENT), InstallmentStatus.SUPERSEDED);
    }

    private void today(String koreanDate) {
        when(clock.instant()).thenReturn(LocalDate.parse(koreanDate).atTime(12, 0)
                .atZone(ZoneId.of("Asia/Seoul")).toInstant());
    }
}
