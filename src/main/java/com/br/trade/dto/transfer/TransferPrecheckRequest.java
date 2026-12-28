package com.br.trade.dto.transfer;

import jakarta.validation.constraints.Positive;

/** INT-TR-07 요청 본문. userId는 돈을 보낼 회원이고 X-User-Id와 같아야 한다. 빠진 칸은 0이라 400이다. */
public record TransferPrecheckRequest(@Positive long userId, @Positive long amount) {
}
