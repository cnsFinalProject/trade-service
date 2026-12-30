package com.br.trade;

import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStepStatus;
import com.br.trade.entity.TransferStepType;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 홈 · 송금 조회 테스트가 같이 쓰는 가짜 데이터. 이름은 회원 번호를 붙인 「가짜이름1」 모양이다. */
public class HomeTestData {

    public static final String NAME = "가짜이름";
    public static final String FINTECH = "1202026999999999999999";

    private final JdbcClient jdbcClient;
    private int serial;

    public HomeTestData(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public void clear() {
        jdbcClient.sql("delete from tb_rmt_stp_d").update();
        jdbcClient.sql("delete from tb_rmt_t").update();
        jdbcClient.sql("delete from tb_rpmt_inst_d").update();
    }

    public long disburse(long contractId, long lenderId, long borrowerId) {
        return disburse(contractId, lenderId, borrowerId, TransferStatus.SUCCEEDED);
    }

    public long disburse(long contractId, long lenderId, long borrowerId, TransferStatus status) {
        return transfer(contractId, "DISBURSE", null, lenderId, borrowerId, 100_000, status);
    }

    /** 회차 금액을 그대로 갚은 송금. 회차 상태는 바꾸지 않는다. */
    public long repay(long contractId, long installmentId, long borrowerId, long lenderId, long amount) {
        return repay(contractId, installmentId, borrowerId, lenderId, amount, TransferStatus.SUCCEEDED);
    }

    public long repay(long contractId, long installmentId, long borrowerId, long lenderId, long amount,
                      TransferStatus status) {
        return transfer(contractId, "REPAY", installmentId, borrowerId, lenderId, amount, status);
    }

    private long transfer(long contractId, String kind, Long installmentId, long senderId, long receiverId,
                          long amount, TransferStatus status) {
        serial++;
        jdbcClient.sql("""
                insert into tb_rmt_t (dmnd_no, idem_key, ctrt_sn, doc_no, prps_cd, inst_sn, sndr_mbr_sn, addrse_mbr_sn,
                                      sndr_nm, addrse_nm, tkmny_fntc_utztn_no, dpst_fntc_utztn_no, amt, schdl_cn,
                                      stts_cd, dmnd_dt, cmptn_dt)
                values (?, ?, ?, 'L-TEST', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '2026-12-01 03:00:00',
                        if(? = 'SUCCEEDED', '2026-12-01 03:00:01', null))
                """)
                .params(Arrays.asList("T-TEST-" + serial, "00000000-0000-0000-0000-%012d".formatted(serial),
                        contractId, kind, installmentId, senderId, receiverId, NAME + senderId, NAME + receiverId,
                        FINTECH + "01", FINTECH + "02", amount, "DISBURSE".equals(kind) ? "[{}]" : null,
                        status.name(), status.name()))
                .update();
        return jdbcClient.sql("select sn from tb_rmt_t where dmnd_no = ?").param("T-TEST-" + serial)
                .query(Long.class).single();
    }

    public void failureCode(long transferId, TransferFailureCode code) {
        jdbcClient.sql("update tb_rmt_t set fail_cd = ? where sn = ?")
                .params(Arrays.asList(code == null ? null : code.name(), transferId)).update();
    }

    public void requestedAt(long transferId, Instant requestedAt) {
        jdbcClient.sql("update tb_rmt_t set dmnd_dt = ? where sn = ?")
                .params(LocalDateTime.ofInstant(requestedAt, ZoneOffset.UTC), transferId).update();
    }

    /** completedAt은 성공한 단계에만 넣는다(DB CHECK). */
    public void step(long transferId, TransferStepType type, TransferStepStatus status, Instant completedAt) {
        serial++;
        jdbcClient.sql("""
                insert into tb_rmt_stp_d (rmt_sn, stp_type_cd, bank_dlng_id, fntc_utztn_no, amt, stts_cd, dmnd_dt, cmptn_dt)
                values (?, ?, ?, ?, 1000, ?, '2026-12-01 03:00:00', ?)
                """)
                .params(Arrays.asList(transferId, type.name(), "M202612345U%09d".formatted(serial), FINTECH + "01",
                        status.name(), completedAt == null ? null : LocalDateTime.ofInstant(completedAt, ZoneOffset.UTC)))
                .update();
    }

    public long installment(long contractId, int version, int no, String label, String dueDate, long amount,
                            String status) {
        jdbcClient.sql("""
                insert into tb_rpmt_inst_d (ctrt_sn, ctrt_ver_no, doc_no, inst_no, inst_indct_nm, dudt_ymd,
                                            prn_clm_amt, int_clm_amt, pay_prn_amt, stts_cd)
                values (?, ?, 'L-TEST', ?, ?, ?, ?, 0, ?, ?)
                """)
                .params(contractId, version, no, label, dueDate, amount, "PAID".equals(status) ? amount : 0, status)
                .update();
        return jdbcClient.sql("select sn from tb_rpmt_inst_d where ctrt_sn = ? and ctrt_ver_no = ? and inst_no = ?")
                .params(contractId, version, no).query(Long.class).single();
    }
}
