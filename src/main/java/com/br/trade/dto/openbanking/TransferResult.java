package com.br.trade.dto.openbanking;

import java.time.Instant;

/** 나눈 이체 결과. completedAt은 SUCCEEDED일 때만 있고 그때는 반드시 있다. */
public record TransferResult(TransferOutcome outcome, Instant completedAt) {
}
