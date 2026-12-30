package com.br.trade.dto.admin;

import com.br.trade.dto.transfer.TransferStatusResponse.Status;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferKind;
import java.time.Instant;

/** INT-TR-05 응답. 이름 · 계좌번호 · 핀테크이용번호 · 은행 응답 코드는 넣지 않는다. */
public record AdminTransferResponse(Item transfer) {

    /**
     * @param status      앱에 보이는 상태. 반환 보류도 CONFIRMING이고 구분은 INT-TR-06이 한다
     * @param failureCode FAILED여도 맞는 코드가 없으면 null
     * @param completedAt 성공한 송금에만 있다
     */
    public record Item(long transferId, String requestNo, TransferKind kind, long amount, Status status,
                       TransferFailureCode failureCode, Instant requestedAt, Instant completedAt) {
    }

    public static AdminTransferResponse of(Transfer transfer) {
        return new AdminTransferResponse(new Item(transfer.getId(), transfer.getRequestNo(), transfer.getKind(),
                transfer.getAmount(), Status.of(transfer.getStatus()), transfer.getFailureCode(),
                transfer.getRequestedAt(), transfer.getCompletedAt()));
    }
}
