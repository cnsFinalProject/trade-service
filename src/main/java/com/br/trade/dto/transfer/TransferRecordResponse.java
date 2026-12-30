package com.br.trade.dto.transfer;

import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferKind;
import java.time.Instant;

/** 명세 공통 데이터 정의의 TransferRecord. 칸의 뜻은 {@link TransferStatusResponse}와 같다. */
public record TransferRecordResponse(
        long transferId,
        String transferNo,
        TransferKind kind,
        long amount,
        TransferStatusResponse.Status status,
        Instant requestedAt,
        Instant withdrawnAt,
        Instant depositedAt,
        String fromLabel,
        String toLabel,
        boolean returned
) {

    private static final String MINE = "내 주계좌";

    /** 상대 이름은 송금에 저장된 것을 쓴다. */
    public static TransferRecordResponse of(Transfer transfer, Instant withdrawnAt, long userId) {
        boolean sent = transfer.getSenderId() == userId;
        return new TransferRecordResponse(transfer.getId(), transfer.getRequestNo(), transfer.getKind(),
                transfer.getAmount(), TransferStatusResponse.Status.of(transfer.getStatus()),
                transfer.getRequestedAt(), withdrawnAt, transfer.getCompletedAt(),
                sent ? MINE : peer(transfer.getSenderName()),
                sent ? peer(transfer.getReceiverName()) : MINE,
                transfer.getFailureCode() == TransferFailureCode.DEPOSIT_REJECTED_RETURNED);
    }

    private static String peer(String name) {
        return name + "님 주계좌";
    }

    /** 이름이 로그에 남지 않게 뺀다. */
    @Override
    public String toString() {
        return "TransferRecordResponse[transferId=" + transferId + "]";
    }
}
