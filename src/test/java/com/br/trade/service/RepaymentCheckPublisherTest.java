package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import com.br.trade.repository.TransferRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.skyscreamer.jsonassert.JSONAssert;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** 상환일이 7 · 5 · 3 · 1일 남은 회차만 repayment-check로 나가는지 실제 MariaDB로 확인한다. */
@SpringBootTest(properties = {
        "SERVICE_TOKEN=test-service-token",
        "spring.jpa.hibernate.ddl-auto=validate"
})
@Testcontainers
class RepaymentCheckPublisherTest {

    private static final long BORROWER_ID = 2L;

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    private RepaymentCheckPublisher publisher;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private TransferRepository transferRepository;

    /** 잠금이 5분 남으므로 한 메서드에서 대상 고르기와 두 번째 호출을 함께 본다. */
    @Test
    void 알릴_날의_안_갚은_회차만_한_번_보낸다() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        disburse(10L, TransferStatus.SUCCEEDED);
        for (int days = 0; days <= 8; days++) {
            insertInstallment(10L, days + 1, today.plusDays(days), 10000 + days, "SCHEDULED");
        }
        disburse(11L, TransferStatus.SUCCEEDED);
        insertInstallment(11L, 1, today.plusDays(3), 20000, "PAID");
        disburse(12L, TransferStatus.UNKNOWN);
        insertInstallment(12L, 1, today.plusDays(3), 30000, "SCHEDULED");

        publisher.publish();

        List<Map<String, Object>> sent = sentEvents();
        assertThat(sent).hasSize(4);
        int[] expectedDays = {1, 3, 5, 7};
        for (int i = 0; i < expectedDays.length; i++) {
            int days = expectedDays[i];
            assertThat(String.valueOf(sent.get(i).get("aggr_sn"))).isEqualTo("10");
            JSONAssert.assertEquals("""
                    {"userId": %d, "contractId": 10, "installmentId": %d, "dueDate": "%s", "amount": %d}
                    """.formatted(BORROWER_ID, installmentId(10L, days + 1), today.plusDays(days), 10000 + days),
                    String.valueOf(sent.get(i).get("telgm_cn")), true);
        }

        publisher.publish();

        assertThat(sentEvents()).hasSize(4);
    }

    private List<Map<String, Object>> sentEvents() {
        return jdbcClient.sql("""
                select aggr_sn, telgm_cn from tb_otbx_evt_t where evt_type_cd = 'repayment-check'
                order by json_value(telgm_cn, '$.dueDate')
                """).query().listOfRows();
    }

    private long installmentId(long contractId, int no) {
        return jdbcClient.sql("select sn from tb_rpmt_inst_d where ctrt_sn = ? and inst_no = ?")
                .params(contractId, no).query(Long.class).single();
    }

    private void disburse(long contractId, TransferStatus status) {
        long id = transferRepository.save(Transfer.builder()
                .requestNo("T-" + contractId).idemKey("00000000-0000-0000-0000-0000000000" + contractId)
                .contractId(contractId).contractNo("L-TEST").kind(TransferKind.DISBURSE)
                .senderId(1L).receiverId(BORROWER_ID).senderName("가짜보냄").receiverName("가짜받음")
                .senderFintechUseNum("120202699999999999999901").receiverFintechUseNum("120202699999999999999902")
                .amount(100000).schedule("[{}]").requestedAt(Instant.now()).build()).getId();
        Integer changed = transactionTemplate.execute(tx -> transferRepository.changeStatus(
                id, List.of(TransferStatus.REQUESTED), status, "SVC:trade-service"));
        assertThat(changed).isEqualTo(1);
    }

    private void insertInstallment(long contractId, int no, LocalDate dueDate, long principal, String status) {
        jdbcClient.sql("""
                insert into tb_rpmt_inst_d (ctrt_sn, ctrt_ver_no, doc_no, inst_no, inst_indct_nm, dudt_ymd,
                                            prn_clm_amt, int_clm_amt, pay_prn_amt, stts_cd)
                values (?, 1, 'L-TEST', ?, ?, ?, ?, 0, ?, ?)
                """)
                .params(contractId, no, String.valueOf(no), dueDate, principal,
                        "PAID".equals(status) ? principal : 0, status)
                .update();
    }
}
