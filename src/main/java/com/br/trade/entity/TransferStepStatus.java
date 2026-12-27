package com.br.trade.entity;

/** 송금 단계 상태. tb_rmt_stp_d.stts_cd 값 (DB CHECK와 동일). */
public enum TransferStepStatus {
    REQUESTED,
    SUCCEEDED,
    /** 확정 거절 */
    REJECTED,
    /** 결과 모름. 다시 보내지 않고 조회로 확정한다(P2) */
    UNKNOWN
}
