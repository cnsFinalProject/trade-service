package com.br.trade.dto.transfer;

import jakarta.validation.constraints.Positive;

/** INT-TR-08 요청 본문. operatorId는 재반환을 누른 운영자 번호이고 로그에만 남긴다. 빠지면 400이다. */
public record TransferReturnRetryRequest(@Positive long operatorId) {
}
