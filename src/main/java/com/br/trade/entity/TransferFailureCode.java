package com.br.trade.entity;

/** 송금 실패 이유. tb_rmt_t.fail_cd 값이고 API TransferStatus.failureCode와 같은 이름이다. */
public enum TransferFailureCode {
    INSUFFICIENT_BALANCE,
    DAILY_LIMIT_EXCEEDED,
    BANK_MAINTENANCE,
    ACCOUNT_SUSPENDED,
    ACCOUNT_CLOSED,
    /** 보내는 계좌와 받는 계좌가 같음 */
    SAME_ACCOUNT,
    /** 입금이 거절돼 보낸 사람에게 돌려줌 */
    DEPOSIT_REJECTED_RETURNED
}
