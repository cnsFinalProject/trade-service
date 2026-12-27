package com.br.trade.entity;

/** 송금 단계 종류. tb_rmt_stp_d.stp_type_cd 값 (DB CHECK와 동일). */
public enum TransferStepType {
    /** 보내는 사람 계좌 → 약정계좌 */
    WITHDRAW,
    /** 약정계좌 → 받는 사람 계좌 */
    DEPOSIT,
    /** 입금이 확정 거절됐을 때 보낸 사람에게 돌려주는 입금이체 */
    RETURN
}
