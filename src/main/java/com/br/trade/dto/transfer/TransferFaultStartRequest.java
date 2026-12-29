package com.br.trade.dto.transfer;

import com.br.trade.entity.TransferStepType;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** INT-TR-09 요청 본문. userId는 보낸 사람이다. 칸이 빠졌거나 모르는 값이면 400이다. */
public record TransferFaultStartRequest(
        @Positive long userId,
        @NotNull TransferStepType step,
        @NotNull TransferFault fault) {
}
