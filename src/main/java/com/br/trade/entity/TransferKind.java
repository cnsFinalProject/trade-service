package com.br.trade.entity;

/** 송금 용도. tb_rmt_t.prps_cd 값 (DB CHECK와 동일). */
public enum TransferKind {
    /** 빌려주기 */
    DISBURSE,
    /** 갚기 */
    REPAY
}
