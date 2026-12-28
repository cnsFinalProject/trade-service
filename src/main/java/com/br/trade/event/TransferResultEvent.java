package com.br.trade.event;

import com.br.trade.entity.TransferFailureCode;
import java.time.Instant;

/**
 * EVT-03 송금 결과(trade → contract). 키는 contractId다. 결과가 확정됐을 때만 보낸다(P2).
 * 일정이 잘못돼 송금을 만들지 못했으면 FAILED이고 transferId · failureCode가 null이다.
 *
 * @param depositedAt 입금 단계의 완료 시각(UTC). 실패면 null
 */
public record TransferResultEvent(
        String requestNo,
        Long transferId,
        long contractId,
        Result result,
        TransferFailureCode failureCode,
        Instant depositedAt
) {

    public static final String TOPIC = "transfer-result";

    public enum Result {
        SUCCEEDED,
        FAILED
    }

    public static TransferResultEvent succeeded(String requestNo, long transferId, long contractId, Instant depositedAt) {
        return new TransferResultEvent(requestNo, transferId, contractId, Result.SUCCEEDED, null, depositedAt);
    }

    public static TransferResultEvent failed(String requestNo, Long transferId, long contractId,
                                             TransferFailureCode failureCode) {
        return new TransferResultEvent(requestNo, transferId, contractId, Result.FAILED, failureCode, null);
    }
}
