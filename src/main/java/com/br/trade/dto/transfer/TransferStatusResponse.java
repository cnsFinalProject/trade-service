package com.br.trade.dto.transfer;

import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import java.time.Instant;

/** 명세 공통 데이터 정의의 TransferStatus. 전체를 채우는 것은 지금은 진행 중인 송금뿐이다. */
public record TransferStatusResponse(
        long transferId,
        String transferNo,
        TransferKind kind,
        long contractId,
        Long installmentId,
        long amount,
        Status status,
        TransferFailureCode failureCode,
        String failureMessage,
        NextAction nextAction,
        Instant requestedAt,
        Instant withdrawnAt,
        Instant depositedAt
) {

    /** 앱에 보이는 송금 상태(명세 코드 정의 transfer.status, 앱) */
    public enum Status {
        REQUESTED,
        CONFIRMING,
        COMPLETED,
        FAILED;

        public static Status of(TransferStatus status) {
            return switch (status) {
                case REQUESTED -> REQUESTED;
                case UNKNOWN, RETURN_HELD -> CONFIRMING;
                case SUCCEEDED -> COMPLETED;
                case FAILED -> FAILED;
            };
        }
    }

    public enum NextAction {
        WAIT
    }

    /** 결과가 정해지지 않은 송금(REQUESTED · UNKNOWN · RETURN_HELD). 출금 전이면 withdrawnAt은 null이다. */
    public static TransferStatusResponse pending(Transfer transfer, Instant withdrawnAt) {
        return new TransferStatusResponse(transfer.getId(), transfer.getRequestNo(), transfer.getKind(),
                transfer.getContractId(), transfer.getInstallmentId(), transfer.getAmount(),
                Status.of(transfer.getStatus()),
                null, null, NextAction.WAIT, transfer.getRequestedAt(), withdrawnAt, null);
    }
}
