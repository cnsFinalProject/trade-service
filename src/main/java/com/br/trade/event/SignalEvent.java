package com.br.trade.event;

import com.br.trade.dto.installment.SignalTarget;
import com.br.trade.entity.Transfer;
import java.time.LocalDate;
import java.util.List;

/**
 * EVT-01 알림 신호(trade → notification). 키는 contractId다. 값이 없는 칸도 빼지 않고 null로 보낸다.
 *
 * @param version       계약 버전. trade는 모르므로 늘 null
 * @param targetUserIds 받을 사람. 여기 적은 사람에게만 간다
 * @param lenderUserId  빌려준 사람. borrowerUserId와 함께 FULLY_PAID · OVERDUE에만 싣는다. notification이 이 값으로 탭과 문구를 가른다
 * @param senderUserId  돈을 보낸 사람. 갚기면 빌린 사람이고, notification이 이 값으로 받는 사람의 역할을 가른다
 */
public record SignalEvent(
        Type type,
        long contractId,
        Integer version,
        List<Long> targetUserIds,
        Long lenderUserId,
        Long borrowerUserId,
        Boolean inPerson,
        String actorNameMasked,
        Long transferId,
        Long senderUserId,
        Long installmentId,
        String label,
        LocalDate dueDate,
        Long amount
) {

    public static final String TOPIC = "signal";

    public enum Type {
        /** 갚은 돈이 도착함. 두 사람에게 간다 */
        REPAID,
        /** 돈이 빠지지 않음. 빌린 사람에게만 간다 */
        REPAY_FAILED,
        /** 입금이 거절돼 돌려줌. 빌린 사람에게만 간다 */
        REPAY_RETURNED,
        /** 마지막 회차까지 다 갚음. 두 사람에게 간다 */
        FULLY_PAID,
        /** 상환일이 지났는데 안 갚음. 회차마다 한 번, 두 사람에게 간다 */
        OVERDUE,
        /** 상환일이 7 · 5 · 3 · 1일 남음. 빌린 사람에게만 간다 */
        DUE_ALERT
    }

    /** 갚기의 결과. 보낸 사람이 빌린 사람이다. */
    public static SignalEvent ofRepayment(Type type, Transfer repayment) {
        long borrowerId = repayment.getSenderId();
        return new SignalEvent(type, repayment.getContractId(), null,
                type == Type.REPAID ? List.of(borrowerId, repayment.getReceiverId()) : List.of(borrowerId),
                null, null, null, null, repayment.getId(), borrowerId, null, null, null, null);
    }

    /** 완납. 마지막 갚기의 보낸 사람이 빌린 사람이고 받는 사람이 빌려준 사람이다. */
    public static SignalEvent fullyPaid(Transfer lastRepayment) {
        long borrowerId = lastRepayment.getSenderId();
        long lenderId = lastRepayment.getReceiverId();
        return new SignalEvent(Type.FULLY_PAID, lastRepayment.getContractId(), null, List.of(borrowerId, lenderId),
                lenderId, borrowerId, null, null, null, null, null, null, null, null);
    }

    public static SignalEvent overdue(SignalTarget target) {
        return new SignalEvent(Type.OVERDUE, target.contractId(), null,
                List.of(target.borrowerId(), target.lenderId()), target.lenderId(), target.borrowerId(),
                null, null, null, null, target.installmentId(), null, null, null);
    }

    public static SignalEvent dueAlert(SignalTarget target) {
        return new SignalEvent(Type.DUE_ALERT, target.contractId(), null, List.of(target.borrowerId()),
                null, null, null, null, null, null,
                target.installmentId(), target.label(), target.dueDate(), target.amount());
    }
}
