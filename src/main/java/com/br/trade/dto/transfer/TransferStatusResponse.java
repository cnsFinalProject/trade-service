package com.br.trade.dto.transfer;

import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import java.time.Instant;

/** 명세 공통 데이터 정의의 TransferStatus. 실패 이유와 다음 할 일은 보는 사람에 따라 다르다. */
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
        RETRY,
        NONE,
        WAIT
    }

    /** 결과가 정해지지 않은 송금(REQUESTED · UNKNOWN · RETURN_HELD). 출금 전이면 withdrawnAt은 null이다. */
    public static TransferStatusResponse pending(Transfer transfer, Instant withdrawnAt) {
        return of(transfer, withdrawnAt, transfer.getSenderId());
    }

    /** 실패 이유는 보낸 사람에게만 준다. 반환 보류는 확인 중으로만 보인다. completedAt은 성공한 송금에만 있다. */
    public static TransferStatusResponse of(Transfer transfer, Instant withdrawnAt, long userId) {
        Status status = Status.of(transfer.getStatus());
        boolean showsFailure = status == Status.FAILED && transfer.getSenderId() == userId;
        NextAction nextAction = switch (status) {
            case REQUESTED, CONFIRMING -> NextAction.WAIT;
            case COMPLETED -> NextAction.NONE;
            case FAILED -> showsFailure ? NextAction.RETRY : NextAction.NONE;
        };
        return new TransferStatusResponse(transfer.getId(), transfer.getRequestNo(), transfer.getKind(),
                transfer.getContractId(), transfer.getInstallmentId(), transfer.getAmount(), status,
                showsFailure ? transfer.getFailureCode() : null,
                showsFailure ? failureMessage(transfer.getFailureCode()) : null,
                nextAction, transfer.getRequestedAt(), withdrawnAt, transfer.getCompletedAt());
    }

    /** 화면에 그대로 나온다. default를 두지 않아 코드가 늘면 컴파일이 멈춘다. 코드가 없는 실패는 출금 거절뿐이라 빠져나간 돈이 없다. */
    private static String failureMessage(TransferFailureCode failureCode) {
        return switch (failureCode) {
            case INSUFFICIENT_BALANCE -> "주계좌 잔액이 부족해요. 빠져나간 돈은 없어요.";
            case DAILY_LIMIT_EXCEEDED -> "하루에 보낼 수 있는 1,000만 원을 넘었어요. 빠져나간 돈은 없어요.";
            case BANK_MAINTENANCE -> "은행 점검 시간이라 보내지 못했어요. 빠져나간 돈은 없어요.";
            case ACCOUNT_SUSPENDED -> "주계좌가 정지돼 보낼 수 없어요. 빠져나간 돈은 없어요.";
            case ACCOUNT_CLOSED -> "주계좌가 해지돼 보낼 수 없어요. 빠져나간 돈은 없어요.";
            case SAME_ACCOUNT -> "보내는 계좌와 받는 계좌가 같아 보낼 수 없어요. 빠져나간 돈은 없어요.";
            case DEPOSIT_REJECTED_RETURNED -> "상대 주계좌에 들어가지 않아 내 주계좌로 돌려드렸어요.";
            case null -> "은행에서 처리되지 않아 보내지 못했어요. 빠져나간 돈은 없어요. 잠시 뒤에 다시 시도해 주세요.";
        };
    }
}
