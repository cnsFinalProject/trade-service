package com.br.trade.event;

import com.br.trade.entity.Installment;
import com.br.trade.entity.Transfer;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * EVT-08 갚기 완료(trade → document). 키는 contractId다. 회차 영수증을 만드는 데 쓴다.
 *
 * @param contractNo            갚을 때 효력이 있던 차용증 번호
 * @param remainingAfter        갚은 뒤 안 갚은 회차의 합
 * @param remainingInstallments 갚은 뒤 안 갚은 회차의 수
 * @param paidAt                입금 단계의 완료 시각(UTC)
 */
public record RepaymentRecordedEvent(
        long contractId,
        String contractNo,
        long installmentId,
        String label,
        LocalDate dueDate,
        long amount,
        long remainingAfter,
        int remainingInstallments,
        Instant paidAt,
        long transferId,
        String transferNo,
        String withdrawTranId,
        String depositTranId
) {

    public static final String TOPIC = "repayment-recorded";

    public static RepaymentRecordedEvent of(Transfer repayment, Installment paid, List<Installment> unpaid,
                                            Instant paidAt, String withdrawTranId, String depositTranId) {
        return new RepaymentRecordedEvent(repayment.getContractId(), repayment.getContractNo(),
                paid.getId(), paid.getLabel(), paid.getDueDate(), repayment.getAmount(),
                unpaid.stream().mapToLong(Installment::getAmount).sum(), unpaid.size(), paidAt,
                repayment.getId(), repayment.getRequestNo(), withdrawTranId, depositTranId);
    }
}
