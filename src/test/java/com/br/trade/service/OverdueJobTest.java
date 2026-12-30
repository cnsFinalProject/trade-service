package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;

import com.br.common.event.OutboxRelay;
import com.br.trade.HomeTestData;
import com.br.trade.dto.installment.SignalTarget;
import com.br.trade.entity.Installment;
import com.br.trade.entity.TransferStatus;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.SignalHistoryRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.skyscreamer.jsonassert.JSONAssert;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 연체 판정과 알림 신호를 실제 MariaDB로 확인한다. 기준일은 2026-01-08(한국)이고 상환일은 하루 전인 01-07이다.
 * outbox와 잠금 시각은 DB가 실제 지금 시각으로 적는다. 기준일이 지난 날짜라 방금 적힌 줄은 「오늘 한 것」으로 잡힌다.
 */
@SpringBootTest(properties = {
        "SERVICE_TOKEN=test-service-token",
        "spring.jpa.hibernate.ddl-auto=validate"
})
@Testcontainers
class OverdueJobTest {

    private static final long CONTRACT = 10L;
    private static final long LENDER = 1L;
    private static final long BORROWER = 2L;
    private static final String NOTIFY_CRON = "0 0 9 * * *";

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @MockitoBean
    private OutboxRelay outboxRelay;

    @MockitoSpyBean
    private OverdueService overdueService;

    @Autowired
    private OverdueJob job;

    @Autowired
    private SignalHistoryRepository historyRepository;

    @Autowired
    private InstallmentRepository installmentRepository;

    @Autowired
    private JdbcClient jdbcClient;

    private HomeTestData data;

    @BeforeEach
    void setUp() {
        data = new HomeTestData(jdbcClient);
        data.clear();
        jdbcClient.sql("delete from tb_otbx_evt_t").update();
        lastRunAt("2026-01-07 00:00:01");
        data.disburse(CONTRACT, LENDER, BORROWER);
    }

    // ---- 판정

    /** 한국 자정은 UTC로 전날 15:00이다. 서버 시간대로 날짜를 세면 앞의 두 줄이 하루 어긋난다. */
    @ParameterizedTest
    @CsvSource({
            "2026-01-07T14:59:59Z, SCHEDULED",
            "2026-01-07T15:00:00Z, OVERDUE",
            "2026-01-07T15:05:00Z, OVERDUE"
    })
    void 상환일_당일은_그대로고_한국_자정이_지나면_연체가_된다(Instant now, String expected) {
        long id = installment(1, "2026-01-07", "SCHEDULED");

        job.judge(Clock.fixed(now, ZoneOffset.UTC));

        assertThat(status(id)).isEqualTo(expected);
        assertThat(signals()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"PAID", "SUPERSEDED"})
    void 갚았거나_대체된_회차는_건드리지_않는다(String status) {
        long id = installment(1, "2026-01-07", status);

        job.signal(at("2026-01-08T09:00"), true);

        assertThat(status(id)).isEqualTo(status);
        assertThat(signals()).isEmpty();
    }

    @Test
    void 고른_뒤에_갚은_회차는_연체로_덮지_않고_신호도_안_보낸다() {
        long id = installment(1, "2026-01-07", "SCHEDULED");
        Installment picked = installmentRepository.findOverdueCandidates(LocalDate.parse("2026-01-08")).getFirst();
        setStatus(id, "PAID");

        overdueService.judge(picked);
        overdueService.signalOverdue(new SignalTarget(id, CONTRACT, LENDER, BORROWER, "1",
                LocalDate.parse("2026-01-07"), 50_000), Instant.parse("2026-01-08T00:00:00Z"));

        assertThat(status(id)).isEqualTo("PAID");
        assertThat(signals()).isEmpty();
    }

    @Test
    void 고른_뒤에_반환이_보류되면_연체로_바꾸지_않는다() {
        long id = installment(1, "2026-01-07", "SCHEDULED");
        Installment picked = installmentRepository.findOverdueCandidates(LocalDate.parse("2026-01-08")).getFirst();
        repay(id, TransferStatus.RETURN_HELD);

        overdueService.judge(picked);

        assertThat(status(id)).isEqualTo("SCHEDULED");
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = {"REQUESTED", "UNKNOWN", "RETURN_HELD"})
    void 고른_뒤에_갚기가_들어오면_연체_신호를_보내지_않는다(TransferStatus late) {
        long id = installment(1, "2026-01-07", "OVERDUE");
        SignalTarget picked = installmentRepository.findOverdueSignalTargets().getFirst();
        repay(id, late);

        overdueService.signalOverdue(picked, Instant.parse("2026-01-08T00:00:00Z"));

        assertThat(notifiedAt(id)).isNull();
        assertThat(signals()).isEmpty();
    }

    @Test
    void 판정을_두_번_돌려도_수정자는_서비스고_상태는_그대로다() {
        long id = installment(1, "2026-01-07", "SCHEDULED");

        job.judge(at("2026-01-08T00:05"));
        job.judge(at("2026-01-08T00:05"));

        assertThat(status(id)).isEqualTo("OVERDUE");
        assertThat(jdbcClient.sql("select last_mdfr_id from tb_rpmt_inst_d where sn = ?").param(id)
                .query(String.class).single()).isEqualTo("SVC:trade-service");
    }

    // ---- 연체 신호

    @Test
    void 자정_판정을_건너뛰어도_아홉_시에_판정하고_한_번만_보낸다() throws Exception {
        long id = installment(1, "2026-01-07", "SCHEDULED");

        job.signal(at("2026-01-08T09:00"), true);
        job.signal(at("2026-01-08T09:00"), true);
        job.signal(at("2026-01-09T09:00"), true);

        assertThat(status(id)).isEqualTo("OVERDUE");
        assertThat(notifiedAt(id)).isEqualTo("2026-01-08 00:00:00");
        List<Map<String, Object>> sent = signals();
        assertThat(sent).hasSize(1);
        assertThat(String.valueOf(sent.getFirst().get("aggr_sn"))).isEqualTo("10");
        JSONAssert.assertEquals("""
                {"type": "OVERDUE", "contractId": 10, "version": null, "targetUserIds": [2, 1],
                 "lenderUserId": 1, "borrowerUserId": 2, "inPerson": null, "actorNameMasked": null,
                 "transferId": null, "senderUserId": null, "installmentId": %d,
                 "label": null, "dueDate": null, "amount": null}
                """.formatted(id), String.valueOf(sent.getFirst().get("telgm_cn")), true);
    }

    @Test
    void 갚기가_실패했으면_바로_연체_신호를_보낸다() {
        long id = installment(1, "2026-01-07", "SCHEDULED");
        repay(id, TransferStatus.FAILED);

        job.signal(at("2026-01-08T09:00"), true);

        assertThat(status(id)).isEqualTo("OVERDUE");
        assertThat(signals("OVERDUE")).containsExactly(id);
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = {"REQUESTED", "UNKNOWN"})
    void 갚는_중이면_연체로만_바꾸고_실패가_확정되면_다음_날_보낸다(TransferStatus undecided) {
        long id = installment(1, "2026-01-07", "SCHEDULED");
        repay(id, undecided);

        job.signal(at("2026-01-08T09:00"), true);

        assertThat(status(id)).isEqualTo("OVERDUE");
        assertThat(notifiedAt(id)).isNull();
        assertThat(signals()).isEmpty();

        setRepayment(id, "FAILED");
        job.signal(at("2026-01-09T09:00"), true);

        assertThat(signals("OVERDUE")).containsExactly(id);
    }

    @Test
    void 갚는_중이던_회차가_성공하면_갚음이_되고_신호는_없다() {
        long id = installment(1, "2026-01-07", "SCHEDULED");
        repay(id, TransferStatus.UNKNOWN);
        job.signal(at("2026-01-08T09:00"), true);

        setRepayment(id, "SUCCEEDED");
        setStatus(id, "PAID");
        job.signal(at("2026-01-09T09:00"), true);

        assertThat(status(id)).isEqualTo("PAID");
        assertThat(signals()).isEmpty();
    }

    @Test
    void 반환_보류_중이면_판정도_신호도_없다() {
        long before = installment(1, "2026-01-07", "SCHEDULED");
        repay(before, TransferStatus.RETURN_HELD);
        data.disburse(11L, LENDER, BORROWER);
        long already = data.installment(11L, 1, 1, "1", "2026-01-06", 50_000, "OVERDUE");
        data.repay(11L, already, BORROWER, LENDER, 50_000, TransferStatus.RETURN_HELD);

        job.signal(at("2026-01-08T09:00"), true);

        assertThat(status(before)).isEqualTo("SCHEDULED");
        assertThat(status(already)).isEqualTo("OVERDUE");
        assertThat(signals()).isEmpty();
    }

    @Test
    void 같은_계약의_다른_회차를_갚는_중이어도_연체_회차는_보낸다() {
        long overdue = installment(1, "2026-01-06", "SCHEDULED");
        long repaying = installment(2, "2026-01-07", "SCHEDULED");
        repay(repaying, TransferStatus.UNKNOWN);

        job.signal(at("2026-01-08T09:00"), true);

        assertThat(status(repaying)).isEqualTo("OVERDUE");
        assertThat(signals("OVERDUE")).containsExactly(overdue);
    }

    @Test
    void 한_건이_실패해도_나머지는_판정하고_보낸다() {
        long broken = installment(1, "2026-01-06", "SCHEDULED");
        long fine = installment(2, "2026-01-07", "SCHEDULED");
        doThrow(new IllegalStateException("가짜 오류")).when(overdueService)
                .judge(argThat(installment -> installment != null && installment.getId() == broken));

        job.signal(at("2026-01-08T09:00"), true);

        assertThat(status(broken)).isEqualTo("SCHEDULED");
        assertThat(status(fine)).isEqualTo("OVERDUE");
        assertThat(signals("OVERDUE")).containsExactly(fine);
    }

    // ---- 상환일 신호

    @Test
    void 상환일이_7_5_3_1일_남은_회차만_빌린_사람에게_보낸다() throws Exception {
        LocalDate today = LocalDate.parse("2026-01-08");
        for (int days = 0; days <= 8; days++) {
            installment(days + 1, today.plusDays(days).toString(), "SCHEDULED");
        }
        data.disburse(11L, LENDER, BORROWER, TransferStatus.UNKNOWN);
        data.installment(11L, 1, 1, "1", "2026-01-11", 50_000, "SCHEDULED");
        data.disburse(12L, LENDER, BORROWER);
        data.installment(12L, 1, 1, "1", "2026-01-11", 50_000, "PAID");

        job.signal(at("2026-01-08T09:00"), true);

        assertThat(jdbcClient.sql("select json_value(telgm_cn, '$.dueDate') d from tb_otbx_evt_t order by d")
                .query(String.class).list())
                .containsExactly("2026-01-09", "2026-01-11", "2026-01-13", "2026-01-15");
        Map<String, Object> first = signals().getFirst();
        assertThat(String.valueOf(first.get("aggr_sn"))).isEqualTo("10");
        JSONAssert.assertEquals("""
                {"type": "DUE_ALERT", "contractId": 10, "version": null, "targetUserIds": [2],
                 "lenderUserId": null, "borrowerUserId": null, "inPerson": null, "actorNameMasked": null,
                 "transferId": null, "senderUserId": null, "installmentId": %d,
                 "label": "2", "dueDate": "2026-01-09", "amount": 50000}
                """.formatted(installmentId(2)), String.valueOf(first.get("telgm_cn")), true);
    }

    @Test
    void 오늘_보낸_상환일_신호만_다시_안_보낸다() {
        long id = installment(1, "2026-01-11", "SCHEDULED");
        job.signal(at("2026-01-08T09:00"), true);
        job.signal(at("2026-01-08T09:00"), true);
        assertThat(signals("DUE_ALERT")).containsExactly(id);

        // 한국 01-08 00:00에 보낸 것은 오늘 보낸 것이다
        jdbcClient.sql("update tb_otbx_evt_t set crt_dt = '2026-01-07 15:00:00'").update();
        job.signal(at("2026-01-08T09:00"), true);
        assertThat(signals("DUE_ALERT")).containsExactly(id);

        // 한국 01-07 23:59:59에 보낸 것은 어제 보낸 것이다
        jdbcClient.sql("update tb_otbx_evt_t set crt_dt = '2026-01-07 14:59:59'").update();
        job.signal(at("2026-01-08T09:00"), true);
        assertThat(signals("DUE_ALERT")).containsExactly(id, id);
    }

    @Test
    void 다른_회차나_다른_종류의_기록은_상환일_신호를_막지_않는다() {
        long first = installment(1, "2026-01-11", "SCHEDULED");
        job.signal(at("2026-01-08T09:00"), true);
        long second = installment(2, "2026-01-13", "SCHEDULED");
        jdbcClient.sql("update tb_otbx_evt_t set telgm_cn = json_replace(telgm_cn, '$.type', 'OVERDUE')").update();

        job.signal(at("2026-01-08T09:00"), true);

        assertThat(signals("DUE_ALERT")).containsExactly(first, second);

        long third = installment(3, "2026-01-15", "SCHEDULED");
        job.signal(at("2026-01-08T09:00"), true);

        assertThat(signals("DUE_ALERT")).containsExactly(first, second, third);
    }

    // ---- 서버가 켜질 때

    @Test
    void 아홉_시에_꺼져_있었으면_켜질_때_보내고_다시_켜도_또_안_보낸다() {
        long overdue = installment(1, "2026-01-07", "SCHEDULED");
        long due = installment(2, "2026-01-11", "SCHEDULED");

        scheduler(NOTIFY_CRON).catchUp(at("2026-01-08T10:00"));
        scheduler(NOTIFY_CRON).catchUp(at("2026-01-08T11:00"));

        assertThat(status(overdue)).isEqualTo("OVERDUE");
        assertThat(signals("OVERDUE")).containsExactly(overdue);
        assertThat(signals("DUE_ALERT")).containsExactly(due);
    }

    @Test
    void 끊긴_작업의_잠금이_남아_있으면_풀린_뒤에_상환일_신호를_보낸다() {
        job.signal(at("2026-01-08T09:00"), true);
        long due = installment(1, "2026-01-09", "SCHEDULED");
        jdbcClient.sql("update shedlock set locked_at = '2026-01-08 00:00:00', lock_until = '2037-01-01 00:00:00'")
                .update();

        scheduler(NOTIFY_CRON).catchUp(at("2026-01-08T09:05"));
        assertThat(signals()).isEmpty();

        lastRunAt("2026-01-08 00:00:00");
        scheduler(NOTIFY_CRON).catchUp(at("2026-01-08T09:16"));
        assertThat(signals("DUE_ALERT")).containsExactly(due);
    }

    @Test
    void 아홉_시_전에_켜지면_기다린다() {
        long id = installment(1, "2026-01-07", "SCHEDULED");

        scheduler(NOTIFY_CRON).catchUp(at("2026-01-08T08:59:59"));

        assertThat(status(id)).isEqualTo("SCHEDULED");
        assertThat(signals()).isEmpty();
    }

    @Test
    void 켜질_때도_설정을_바꾼_알림_시각을_따른다() {
        long id = installment(1, "2026-01-07", "SCHEDULED");

        scheduler("0 30 10 * * *").catchUp(at("2026-01-08T10:29:59"));
        assertThat(signals()).isEmpty();

        scheduler("0 30 10 * * *").catchUp(at("2026-01-08T10:30"));
        assertThat(signals("OVERDUE")).containsExactly(id);
    }

    @Test
    void 알림을_꺼_두면_켜질_때도_아무것도_안_한다() {
        long id = installment(1, "2026-01-07", "SCHEDULED");

        scheduler("-").catchUp(at("2026-01-08T10:00"));

        assertThat(status(id)).isEqualTo("SCHEDULED");
        assertThat(signals()).isEmpty();
    }

    @Test
    void 아홉_시에_건너뛴_회차는_그날_다시_켜도_안_보내고_다음_날_보낸다() {
        long id = installment(1, "2026-01-07", "SCHEDULED");
        repay(id, TransferStatus.UNKNOWN);
        job.signal(at("2026-01-08T09:00"), true);
        setRepayment(id, "FAILED");

        scheduler(NOTIFY_CRON).catchUp(at("2026-01-08T11:00"));
        assertThat(signals()).isEmpty();

        job.signal(at("2026-01-09T09:00"), true);
        assertThat(signals("OVERDUE")).containsExactly(id);
    }

    private OverdueScheduler scheduler(String notifyCron) {
        return new OverdueScheduler(job, historyRepository, notifyCron);
    }

    /** 한국 시각. */
    private static Clock at(String koreanTime) {
        return Clock.fixed(LocalDateTime.parse(koreanTime).atZone(ZoneId.of("Asia/Seoul")).toInstant(), ZoneOffset.UTC);
    }

    /** 마지막으로 돈 시각을 되돌린다. 줄을 지우면 ShedLock이 이미 만든 줄로 알고 잠그지 못한다. */
    private void lastRunAt(String utc) {
        jdbcClient.sql("update shedlock set locked_at = ?, lock_until = ?").params(utc, utc).update();
    }

    private long installment(int no, String dueDate, String status) {
        return data.installment(CONTRACT, 1, no, String.valueOf(no), dueDate, 50_000, status);
    }

    private long installmentId(int no) {
        return jdbcClient.sql("select sn from tb_rpmt_inst_d where ctrt_sn = ? and inst_no = ?")
                .params(CONTRACT, no).query(Long.class).single();
    }

    private void repay(long installmentId, TransferStatus status) {
        data.repay(CONTRACT, installmentId, BORROWER, LENDER, 50_000, status);
    }

    private void setRepayment(long installmentId, String status) {
        jdbcClient.sql("""
                update tb_rmt_t set stts_cd = ?, cmptn_dt = if(? = 'SUCCEEDED', '2026-01-08 03:00:00', null)
                 where inst_sn = ?
                """).params(status, status, installmentId).update();
    }

    private void setStatus(long installmentId, String status) {
        jdbcClient.sql("update tb_rpmt_inst_d set stts_cd = ?, pay_prn_amt = prn_clm_amt where sn = ?")
                .params(status, installmentId).update();
    }

    private String status(long installmentId) {
        return jdbcClient.sql("select stts_cd from tb_rpmt_inst_d where sn = ?").param(installmentId)
                .query(String.class).single();
    }

    private String notifiedAt(long installmentId) {
        return jdbcClient.sql("""
                select date_format(arg_noti_sndng_dt, '%Y-%m-%d %H:%i:%s') t from tb_rpmt_inst_d where sn = ?
                """).param(installmentId).query((rs, n) -> new String[] {rs.getString("t")}).single()[0];
    }

    private List<Map<String, Object>> signals() {
        return jdbcClient.sql("""
                select aggr_sn, telgm_cn from tb_otbx_evt_t where evt_type_cd = 'signal'
                 order by json_value(telgm_cn, '$.installmentId') + 0
                """).query().listOfRows();
    }

    /** 이 종류로 나간 신호의 회차 번호. */
    private List<Long> signals(String type) {
        return jdbcClient.sql("""
                select json_value(telgm_cn, '$.installmentId') + 0 id from tb_otbx_evt_t
                 where evt_type_cd = 'signal' and json_value(telgm_cn, '$.type') = ? order by id
                """).param(type).query(Long.class).list();
    }
}
