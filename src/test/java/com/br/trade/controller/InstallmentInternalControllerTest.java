package com.br.trade.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** INT-TR-02를 주소부터 DB까지 확인한다. validate: 엔티티가 Flyway 표와 다르면 켜지지 않는다. */
@SpringBootTest(properties = {"SERVICE_TOKEN=test-service-token", "spring.jpa.hibernate.ddl-auto=validate"})
@AutoConfigureMockMvc
@Testcontainers
class InstallmentInternalControllerTest {

    private static final long CONTRACT_ID = 10L;

    /** 기본 격리 수준을 일부러 낮춘다. MariaDB 기본값(REPEATABLE READ)이면 코드에 격리 수준이 없어도 통과한다. */
    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"))
            .withCommand("--transaction-isolation=READ-COMMITTED");

    @Autowired
    MockMvc mockMvc;
    @Autowired
    InstallmentRepository installmentRepository;
    @Autowired
    TransferRepository transferRepository;
    @Autowired
    TransactionTemplate transactionTemplate;
    @Autowired
    JdbcClient jdbcClient;
    @MockitoSpyBean
    TransferRepository transferRepositorySpy;

    @BeforeEach
    void setUp() {
        transferRepository.deleteAllInBatch();
        installmentRepository.deleteAllInBatch();
    }

    @Test
    void 안_갚은_회차만_순서대로_주고_남은_돈은_그_합이다() throws Exception {
        insertInstallment(CONTRACT_ID, 1, 1, "1", 100, "SUPERSEDED");
        insertInstallment(CONTRACT_ID, 2, 4, "3", 4000, "SCHEDULED");
        insertInstallment(CONTRACT_ID, 2, 3, "2-2", 3000, "SCHEDULED");
        insertInstallment(CONTRACT_ID, 2, 2, "2-1", 2000, "OVERDUE");
        insertInstallment(CONTRACT_ID, 2, 1, "1", 1000, "PAID");
        insertInstallment(99, 1, 1, "1", 9000, "SCHEDULED"); // 다른 계약

        call(CONTRACT_ID).andExpect(status().isOk())
                .andExpect(content().json("""
                        {"remaining": 9000,
                         "items": [
                           {"installmentId": %d, "label": "2-1", "dueDate": "2027-01-02", "amount": 2000, "status": "OVERDUE"},
                           {"installmentId": %d, "label": "2-2", "dueDate": "2027-01-03", "amount": 3000, "status": "SCHEDULED"},
                           {"installmentId": %d, "label": "3", "dueDate": "2027-01-04", "amount": 4000, "status": "SCHEDULED"}],
                         "pendingRepayment": null}
                        """.formatted(installmentId("2-1"), installmentId("2-2"), installmentId("3")),
                        JsonCompareMode.STRICT));
    }

    @Test
    void 금액은_원금과_이자의_합이다() throws Exception {
        insertInstallment(CONTRACT_ID, 1, 1, "1", 1000, "SCHEDULED");
        jdbcClient.sql("update tb_rpmt_inst_d set int_clm_amt = 50").update();

        call(CONTRACT_ID).andExpect(jsonPath("$.remaining").value(1050))
                .andExpect(jsonPath("$.items[0].amount").value(1050));
    }

    @ParameterizedTest
    @CsvSource({"REQUESTED,REQUESTED", "UNKNOWN,CONFIRMING", "RETURN_HELD,CONFIRMING"})
    void 결과가_안_정해진_갚기는_앱에_보이는_상태로_준다(TransferStatus status, String shown) throws Exception {
        insertInstallment(CONTRACT_ID, 1, 1, "1", 1000, "SCHEDULED");
        long installmentId = installmentId("1");
        saveTransfer(TransferKind.REPAY, installmentId, status);

        call(CONTRACT_ID).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.pendingRepayment.length()").value(3))
                .andExpect(jsonPath("$.pendingRepayment.installmentId").value(installmentId))
                .andExpect(jsonPath("$.pendingRepayment.amount").value(1000))
                .andExpect(jsonPath("$.pendingRepayment.status").value(shown));
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = {"SUCCEEDED", "FAILED"})
    void 결과가_정해진_갚기는_나오지_않는다(TransferStatus status) throws Exception {
        insertInstallment(CONTRACT_ID, 1, 1, "1", 1000, "SCHEDULED");
        saveTransfer(TransferKind.REPAY, installmentId("1"), status);

        call(CONTRACT_ID).andExpect(status().isOk()).andExpect(jsonPath("$.pendingRepayment").isEmpty());
    }

    @Test
    void 두_조회_사이에_갚기가_끝나도_앞_시점의_회차와_갚기를_같이_준다() throws Exception {
        insertInstallment(CONTRACT_ID, 1, 1, "1", 1000, "SCHEDULED");
        long installmentId = installmentId("1");
        saveTransfer(TransferKind.REPAY, installmentId, TransferStatus.REQUESTED);
        TransactionTemplate otherTransaction = new TransactionTemplate(transactionTemplate.getTransactionManager(),
                new DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRES_NEW));
        // 리포지토리는 인터페이스라 callRealMethod를 못 쓴다. spy의 기본 동작이 진짜 조회다
        Answer<?> realFind = mockingDetails(transferRepositorySpy).getMockCreationSettings().getDefaultAnswer();
        doAnswer(find -> {
            otherTransaction.executeWithoutResult(tx -> finishRepayment(installmentId));
            return realFind.answer(find);
        }).doAnswer(realFind).when(transferRepositorySpy).findPendingRepayment(CONTRACT_ID);

        call(CONTRACT_ID).andExpect(status().isOk())
                .andExpect(jsonPath("$.remaining").value(1000))
                .andExpect(jsonPath("$.items[0].installmentId").value(installmentId))
                .andExpect(jsonPath("$.items[0].status").value("SCHEDULED"))
                .andExpect(jsonPath("$.pendingRepayment.installmentId").value(installmentId))
                .andExpect(jsonPath("$.pendingRepayment.status").value("REQUESTED"));

        call(CONTRACT_ID).andExpect(status().isOk())
                .andExpect(content().json("{\"remaining\": 0, \"items\": [], \"pendingRepayment\": null}",
                        JsonCompareMode.STRICT));
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = {"REQUESTED", "UNKNOWN", "RETURN_HELD"})
    void 진행_중인_대여_송금은_갚기로_나오지_않는다(TransferStatus status) throws Exception {
        saveTransfer(TransferKind.DISBURSE, null, status);

        call(CONTRACT_ID).andExpect(status().isOk()).andExpect(jsonPath("$.pendingRepayment").isEmpty());
    }

    @Test
    void 회차가_없는_계약이면_200에_빈_목록이다() throws Exception {
        call(CONTRACT_ID).andExpect(status().isOk())
                .andExpect(content().json("{\"remaining\": 0, \"items\": [], \"pendingRepayment\": null}",
                        JsonCompareMode.STRICT));
    }

    @Test
    void 서비스_토큰이_없으면_401이다() throws Exception {
        mockMvc.perform(get("/internal/contracts/10/installments/remaining"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    /** 회원 헤더 없이 부른다(notification · 이벤트 처리). */
    private ResultActions call(long contractId) throws Exception {
        return mockMvc.perform(get("/internal/contracts/{contractId}/installments/remaining", contractId)
                .header("X-Service-Token", "test-service-token"));
    }

    private void finishRepayment(long installmentId) {
        long transferId = jdbcClient.sql("select sn from tb_rmt_t where inst_sn = ?").param(installmentId)
                .query(Long.class).single();
        assertThat(transferRepository.changeStatus(transferId, List.of(TransferStatus.REQUESTED),
                TransferStatus.SUCCEEDED, "SVC:trade-service")).isEqualTo(1);
        assertThat(jdbcClient.sql("update tb_rpmt_inst_d set stts_cd = 'PAID', pay_prn_amt = prn_clm_amt where sn = ?")
                .param(installmentId).update()).isEqualTo(1);
    }

    private void insertInstallment(long contractId, int version, int no, String label, long principal, String status) {
        jdbcClient.sql("""
                insert into tb_rpmt_inst_d (ctrt_sn, ctrt_ver_no, doc_no, inst_no, inst_indct_nm, dudt_ymd,
                                            prn_clm_amt, int_clm_amt, pay_prn_amt, stts_cd)
                values (?, ?, 'L-TEST', ?, ?, ?, ?, 0, ?, ?)
                """)
                .params(contractId, version, no, label, "2027-01-0" + no, principal,
                        "PAID".equals(status) ? principal : 0, status)
                .update();
    }

    private long installmentId(String label) {
        return jdbcClient.sql("""
                select sn from tb_rpmt_inst_d where ctrt_sn = ? and inst_indct_nm = ? and stts_cd <> 'SUPERSEDED'
                """).params(CONTRACT_ID, label).query(Long.class).single();
    }

    private void saveTransfer(TransferKind kind, Long installmentId, TransferStatus status) {
        long id = transferRepository.save(Transfer.builder()
                .requestNo("T-1").idemKey("00000000-0000-0000-0000-000000000001")
                .contractId(CONTRACT_ID).contractNo("L-TEST").kind(kind).installmentId(installmentId)
                .senderId(1L).receiverId(2L).senderName("가짜보냄").receiverName("가짜받음")
                .senderFintechUseNum("120202699999999999999901").receiverFintechUseNum("120202699999999999999902")
                .amount(1000).schedule("[{}]").requestedAt(Instant.now()).build()).getId();
        if (status != TransferStatus.REQUESTED) {
            Integer changed = transactionTemplate.execute(tx -> transferRepository.changeStatus(
                    id, List.of(TransferStatus.REQUESTED), status, "SVC:trade-service"));
            assertThat(changed).isEqualTo(1);
        }
    }
}
