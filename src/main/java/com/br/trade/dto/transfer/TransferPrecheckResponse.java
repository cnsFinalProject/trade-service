package com.br.trade.dto.transfer;

/** INT-TR-07 응답. 통과면 reason이 null이다. */
public record TransferPrecheckResponse(boolean ok, TransferBlockReason reason) {
}
