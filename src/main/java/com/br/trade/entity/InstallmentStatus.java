package com.br.trade.entity;

/** 상환 회차 상태. tb_rpmt_inst_d.stts_cd 값 (DB CHECK와 동일). */
public enum InstallmentStatus {
    SCHEDULED,
    PAID,
    OVERDUE,
    /** 일정 변경으로 새 회차에 대체됨 */
    SUPERSEDED
}
