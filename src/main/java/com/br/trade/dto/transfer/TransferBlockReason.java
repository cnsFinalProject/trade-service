package com.br.trade.dto.transfer;

/** 송금 전 확인에서 막힌 이유(INT-TR-07 reason). */
public enum TransferBlockReason {
    INSUFFICIENT_BALANCE,
    DAILY_LIMIT_EXCEEDED,
    BANK_MAINTENANCE
}
