package com.br.trade.dto.transfer;

import com.br.trade.dto.transfer.TransferDisburseRequest.Party;

/** 갚기 송금 접수 값. amount는 앱이 보낸 값이라 회차 금액과 비교만 한다. sender는 빌린 사람, receiver는 빌려준 사람이다. */
public record TransferRepayRequest(
        String idemKey,
        long contractId,
        long installmentId,
        long amount,
        Party sender,
        Party receiver
) {
}
