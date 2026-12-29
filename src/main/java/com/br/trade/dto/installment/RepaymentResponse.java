package com.br.trade.dto.installment;

import com.br.trade.dto.transfer.TransferStatusResponse;

/** API-TR-04 응답. 새로 접수하면 REQUESTED, 같은 멱등 키로 다시 온 요청이면 첫 송금의 지금 상태다. */
public record RepaymentResponse(long transferId, TransferStatusResponse.Status status) {
}
