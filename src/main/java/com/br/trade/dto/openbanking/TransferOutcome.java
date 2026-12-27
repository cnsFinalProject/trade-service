package com.br.trade.dto.openbanking;

/** 이체 결과 다섯 가지. UNKNOWN은 실패가 아니라 결과조회로 확정할 것이다(P2). */
public enum TransferOutcome {
    SUCCEEDED,
    REJECTED,
    MAINTENANCE,
    NOT_RECEIVED,
    UNKNOWN
}
