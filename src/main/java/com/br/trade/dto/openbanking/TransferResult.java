package com.br.trade.dto.openbanking;

import java.time.Instant;

/**
 * 나눈 이체 결과. completedAt은 SUCCEEDED일 때만 있고 그때는 반드시 있다.
 * bankRspCode는 REJECTED일 때만 있고 실패 이유를 고르는 데만 쓴다. 등록 계좌 없음(A0304)은 은행 코드가 없어 null이다.
 */
public record TransferResult(TransferOutcome outcome, Instant completedAt, String bankRspCode) {

    public TransferResult(TransferOutcome outcome, Instant completedAt) {
        this(outcome, completedAt, null);
    }
}
