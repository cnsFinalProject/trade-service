package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.br.trade.dto.installment.InstallmentListResponse;
import com.br.trade.dto.transfer.ScheduleItem;
import com.br.trade.event.ChangeAcceptedEvent;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(properties = "SERVICE_TOKEN=test-service-token")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class ScheduleChangeServiceTest {

    private static final AtomicLong CONTRACT_IDS = new AtomicLong(5000);
    private static final long LENDER = 1;
    private static final long BORROWER = 2;
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Seoul"));
    private static final LocalDate FEB = TODAY.plusMonths(2);
    private static final LocalDate MAR = TODAY.plusMonths(3);

    @Container
    @ServiceConnection
    static final MariaDBContainer MARIADB = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    private ScheduleChangeService service;
    @Autowired
    private InstallmentQueryService queryService;
    @Autowired
    private JdbcClient jdbcClient;
    @Autowired
    private TransactionTemplate transactionTemplate;

    private long contractId;

    /** 1회차는 갚았고 2·3회차 1000원씩 남은 계약. */
    @BeforeEach
    void setUp() {
        contractId = CONTRACT_IDS.incrementAndGet();
        transfer("DISBURSE", null, "SUCCEEDED");
        installment(1, TODAY.minusMonths(1), "PAID");
        installment(2, FEB, "SCHEDULED");
        installment(3, MAR, "SCHEDULED");
    }

    @Test
    void 회차를_나누면_옛_회차를_닫고_새_버전으로_넣는다() {
        long remaining = list(false).remaining();

        apply(2, item("2-1", FEB, 400), item("2-2", FEB.plusDays(10), 600), item("3", MAR, 1000));

        assertThat(rows()).containsExactly(
                "v1 #1 1 PAID 1000 parent=- L-OLD " + TODAY.minusMonths(1),
                "v1 #2 2 SUPERSEDED 1000 parent=- L-OLD " + FEB,
                "v1 #3 3 SUPERSEDED 1000 parent=- L-OLD " + MAR,
                "v2 #1 2-1 SCHEDULED 400 parent=2 L-NEW " + FEB,
                "v2 #2 2-2 SCHEDULED 600 parent=2 L-NEW " + FEB.plusDays(10),
                "v2 #3 3 SCHEDULED 1000 parent=- L-NEW " + MAR);
        assertThat(list(false).remaining()).isEqualTo(remaining).isEqualTo(2000);
        assertThat(list(false).installments()).extracting(InstallmentListResponse.Item::label)
                .containsExactly("1", "2-1", "2-2", "3");
        assertThat(list(true).installments()).extracting(InstallmentListResponse.Item::label)
                .containsExactlyInAnyOrder("1", "2", "3", "2-1", "2-2", "3");
    }

    @Test
    void 나눈_회차를_또_나누고_날짜만_미룰_수_있다() {
        apply(2, item("2-1", FEB, 400), item("2-2", FEB.plusDays(10), 600), item("3", MAR, 1000));

        apply(3, item("2-1-1", FEB, 100), item("2-1-2", FEB.plusDays(1), 300),
                item("2-2", FEB.plusDays(15), 600), item("3", MAR.plusDays(5), 1000));

        assertThat(rows()).filteredOn(row -> row.startsWith("v3")).containsExactly(
                "v3 #1 2-1-1 SCHEDULED 100 parent=2-1 L-NEW " + FEB,
                "v3 #2 2-1-2 SCHEDULED 300 parent=2-1 L-NEW " + FEB.plusDays(1),
                "v3 #3 2-2 SCHEDULED 600 parent=- L-NEW " + FEB.plusDays(15),
                "v3 #4 3 SCHEDULED 1000 parent=- L-NEW " + MAR.plusDays(5));
        assertThat(rows()).filteredOn(row -> row.startsWith("v2")).hasSize(3).allMatch(row -> row.contains("SUPERSEDED"));
    }

    @Test
    void 연체된_회차를_미루면_예정으로_돌아온다() {
        jdbcClient.sql("""
                UPDATE tb_rpmt_inst_d SET stts_cd = 'OVERDUE', dudt_ymd = ? WHERE ctrt_sn = ? AND inst_no = 2
                """).params(TODAY.minusDays(3), contractId).update();

        apply(2, item("2", FEB, 1000), item("3", MAR, 1000));

        assertThat(statuses()).containsExactly("PAID", "SUPERSEDED", "SUPERSEDED", "SCHEDULED", "SCHEDULED");
    }

    @Test
    void 새_상환일이_어제면_연체_오늘이면_예정이다() {
        apply(2, item("2-1", TODAY.minusDays(1), 500), item("2-2", TODAY, 500), item("3", MAR, 1000));

        assertThat(statuses()).containsExactly("PAID", "SUPERSEDED", "SUPERSEDED", "OVERDUE", "SCHEDULED", "SCHEDULED");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "합이 1원 다름 | 2-1:0:400,2-2:1:599,3:30:1000",
            "이름 중복     | 2-1:0:400,2-1:1:600,3:30:1000",
            "날짜 같음     | 2-1:0:400,2-2:0:600,3:30:1000",
            "날짜 거꾸로   | 2-1:1:400,2-2:0:600,3:30:1000",
            "빈 일정       | ''"})
    void 일정이_틀리면_적용하지_않고_기록만_남긴다(String reason, String schedule, CapturedOutput output) {
        List<ScheduleItem> items = Arrays.stream(schedule.split(",")).filter(text -> !text.isEmpty())
                .map(text -> text.split(":"))
                .map(p -> item(p[0], FEB.plusDays(Long.parseLong(p[1])), Long.parseLong(p[2]))).toList();

        assertNotApplied(event(2, items), output);
    }

    @Test
    void 일정이_없으면_적용하지_않는다(CapturedOutput output) {
        assertNotApplied(event(2, null), output);
    }

    @Test
    void 서명_뒤에_갚아서_남은_돈이_다르면_적용하지_않는다(CapturedOutput output) {
        jdbcClient.sql("""
                UPDATE tb_rpmt_inst_d SET stts_cd = 'PAID', pay_prn_amt = 1000 WHERE ctrt_sn = ? AND inst_no = 2
                """).param(contractId).update();

        assertNotApplied(event(2, List.of(item("2", FEB, 1000), item("3", MAR, 1000))), output);
    }

    @Test
    void 회차가_없는_계약이면_적용하지_않는다(CapturedOutput output) {
        contractId = CONTRACT_IDS.incrementAndGet();

        assertNotApplied(event(2, List.of(item("1", FEB, 1000))), output);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void 버전이_같거나_낮으면_건너뛴다(int version, CapturedOutput output) {
        apply(2, item("2", FEB, 1000), item("3", MAR, 1000));
        List<String> before = rows();
        ConsumerRecord<String, String> record = record();

        service.apply(record, event(version, List.of(item("2", FEB, 1000), item("3", MAR, 1000))));

        assertThat(rows()).isEqualTo(before);
        assertThat(processed(record)).isTrue();
        assertThat(output.getAll()).contains("변경 일정 건너뜀");
    }

    @Test
    void 같은_이벤트가_두_번_오면_한_번만_적용한다(CapturedOutput output) {
        ConsumerRecord<String, String> record = record();
        ChangeAcceptedEvent event = event(2, List.of(item("2", FEB, 1000), item("3", MAR, 1000)));
        service.apply(record, event);
        List<String> before = rows();

        service.apply(record, event);

        assertThat(rows()).isEqualTo(before).hasSize(5);
        assertThat(output.getAll()).doesNotContain("변경 일정 건너뜀");
    }

    @ParameterizedTest
    @ValueSource(strings = {"REQUESTED", "UNKNOWN", "RETURN_HELD"})
    void 갚는_중이면_예외를_내고_실패로_끝난_뒤_다시_오면_적용한다(String pending) {
        long transferId = transfer("REPAY", installmentId(2), pending);
        List<String> before = rows();
        ConsumerRecord<String, String> record = record();
        ChangeAcceptedEvent event = event(2, List.of(item("2", FEB, 1000), item("3", MAR, 1000)));

        assertThatThrownBy(() -> service.apply(record, event)).isInstanceOf(IllegalStateException.class);
        assertThat(rows()).isEqualTo(before);
        assertThat(processed(record)).isFalse();

        jdbcClient.sql("UPDATE tb_rmt_t SET stts_cd = 'FAILED', cmptn_dt = UTC_TIMESTAMP(3) WHERE sn = ?")
                .param(transferId).update();
        service.apply(record, event);
        assertThat(statuses()).containsExactly("PAID", "SUPERSEDED", "SUPERSEDED", "SCHEDULED", "SCHEDULED");
    }

    @Test
    void 갚기가_먼저_잠그면_기다렸다가_갚는_중으로_거절한다() throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> repaying = CompletableFuture.runAsync(() -> transactionTemplate.executeWithoutResult(tx -> {
            jdbcClient.sql("SELECT sn FROM tb_rpmt_inst_d WHERE ctrt_sn = ? FOR UPDATE").param(contractId)
                    .query(Long.class).list();
            locked.countDown();
            await(release);
            transfer("REPAY", installmentId(2), "REQUESTED");
        }));
        assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

        CompletableFuture<Void> changing = CompletableFuture.runAsync(
                () -> apply(2, item("2", FEB, 1000), item("3", MAR, 1000)));

        assertThatThrownBy(() -> changing.get(1, TimeUnit.SECONDS)).isInstanceOf(java.util.concurrent.TimeoutException.class);
        release.countDown();
        repaying.get(10, TimeUnit.SECONDS);
        assertThatThrownBy(() -> changing.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(IllegalStateException.class);
        assertThat(statuses()).containsExactly("PAID", "SCHEDULED", "SCHEDULED");
    }

    private void assertNotApplied(ChangeAcceptedEvent event, CapturedOutput output) {
        List<String> before = rows();
        ConsumerRecord<String, String> record = record();

        service.apply(record, event);

        assertThat(rows()).isEqualTo(before);
        assertThat(processed(record)).isTrue();
        assertThat(output.getAll()).contains("변경 일정을 적용하지 않음");
    }

    private void apply(int version, ScheduleItem... items) {
        service.apply(record(), event(version, List.of(items)));
    }

    private ChangeAcceptedEvent event(int version, List<ScheduleItem> items) {
        return new ChangeAcceptedEvent(contractId, 31L, version, "L-NEW", items);
    }

    private static ScheduleItem item(String label, LocalDate dueDate, long amount) {
        return new ScheduleItem(label, dueDate, amount);
    }

    private ConsumerRecord<String, String> record() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(ChangeAcceptedEvent.TOPIC, 0, 0,
                String.valueOf(contractId), "{}");
        record.headers().add("eventId", UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
        return record;
    }

    private boolean processed(ConsumerRecord<String, String> record) {
        String eventId = new String(record.headers().lastHeader("eventId").value(), StandardCharsets.UTF_8);
        return jdbcClient.sql("SELECT COUNT(*) FROM tb_prcs_evt_l WHERE evt_id = ?").param(eventId)
                .query(Long.class).single() == 1;
    }

    private InstallmentListResponse list(boolean includeSuperseded) {
        return queryService.getInstallments(contractId, BORROWER, includeSuperseded);
    }

    private List<String> rows() {
        return jdbcClient.sql("""
                SELECT CONCAT('v', i.ctrt_ver_no, ' #', i.inst_no, ' ', i.inst_indct_nm, ' ', i.stts_cd, ' ', i.clm_amt,
                              ' parent=', COALESCE(p.inst_indct_nm, '-'), ' ', i.doc_no, ' ', i.dudt_ymd)
                FROM tb_rpmt_inst_d i LEFT JOIN tb_rpmt_inst_d p ON p.sn = i.up_inst_sn
                WHERE i.ctrt_sn = ? ORDER BY i.ctrt_ver_no, i.inst_no
                """).param(contractId).query(String.class).list();
    }

    private List<String> statuses() {
        return jdbcClient.sql("SELECT stts_cd FROM tb_rpmt_inst_d WHERE ctrt_sn = ? ORDER BY ctrt_ver_no, inst_no")
                .param(contractId).query(String.class).list();
    }

    private long installmentId(int no) {
        return jdbcClient.sql("SELECT sn FROM tb_rpmt_inst_d WHERE ctrt_sn = ? AND ctrt_ver_no = 1 AND inst_no = ?")
                .params(contractId, no).query(Long.class).single();
    }

    private void installment(int no, LocalDate dueDate, String status) {
        jdbcClient.sql("""
                INSERT INTO tb_rpmt_inst_d (ctrt_sn, ctrt_ver_no, doc_no, inst_no, inst_indct_nm, dudt_ymd, prn_clm_amt,
                                            int_clm_amt, pay_prn_amt, stts_cd)
                VALUES (?, 1, 'L-OLD', ?, ?, ?, 1000, 0, ?, ?)
                """).params(contractId, no, String.valueOf(no), dueDate, status.equals("PAID") ? 1000 : 0, status).update();
    }

    private long transfer(String kind, Long installmentId, String status) {
        String key = UUID.randomUUID().toString();
        boolean repay = kind.equals("REPAY");
        jdbcClient.sql("""
                INSERT INTO tb_rmt_t (dmnd_no, idem_key, ctrt_sn, doc_no, prps_cd, inst_sn, sndr_mbr_sn, addrse_mbr_sn,
                                      sndr_nm, addrse_nm, tkmny_fntc_utztn_no, dpst_fntc_utztn_no, amt, schdl_cn, stts_cd,
                                      dmnd_dt, cmptn_dt)
                VALUES (?, ?, ?, 'L-OLD', ?, ?, ?, ?, '가짜하나', '가짜둘', '120202699999999999999901',
                        '120202699999999999999902', 1000, '[{}]', ?, UTC_TIMESTAMP(3),
                        IF(? = 'SUCCEEDED', UTC_TIMESTAMP(3), NULL))
                """).params(Arrays.asList(key.substring(0, 20), key, contractId, kind, installmentId, repay ? BORROWER : LENDER,
                repay ? LENDER : BORROWER, status, status)).update();
        return jdbcClient.sql("SELECT sn FROM tb_rmt_t WHERE idem_key = ?").param(key).query(Long.class).single();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(20, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
