package com.br.trade.event;

import com.br.trade.entity.Installment;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepType;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * EVT-09 완납(trade → contract, document). 키는 contractId다.
 * contract는 계약을 완납으로 바꾸고 document는 완납 확인서와 거래 내역 증명서를 만든다.
 *
 * @param paidOffAt    마지막 갚기의 입금 완료 시각(UTC)
 * @param paidTotal    갚은 회차의 합. API-TR-03의 paid와 같다
 * @param installments 갚은 회차 모두(일정을 바꾸기 전에 갚은 것 포함). 상환일 순서
 * @param transfers    성공한 대여 송금과 갚기. 끝난 순서
 */
public record AllPaidEvent(
        long contractId,
        Instant paidOffAt,
        long paidTotal,
        List<PaidInstallment> installments,
        List<CompletedTransfer> transfers
) {

    public static final String TOPIC = "all-paid";

    public record PaidInstallment(long installmentId, String label, long amount, Instant paidAt) {
    }

    /** @param installmentLabel 갚은 회차. 대여 송금이면 null */
    public record CompletedTransfer(TransferKind kind, String installmentLabel, String fromName, String toName,
                                    long amount, Instant withdrawnAt, Instant depositedAt, String withdrawTranId,
                                    String depositTranId) {

        /** 이름이 로그에 남지 않게 뺀다. */
        @Override
        public String toString() {
            return "CompletedTransfer[kind=" + kind + ", installmentLabel=" + installmentLabel + "]";
        }
    }

    /**
     * 기록이 어긋나 빠진 값이 있으면 예외를 던진다.
     *
     * @param paid      갚은 회차 모두. 준 순서대로 싣는다
     * @param succeeded 성공한 송금 모두. 준 순서대로 싣는다
     * @param steps     succeeded의 성공한 단계 모두
     */
    public static AllPaidEvent of(long contractId, Instant paidOffAt, List<Installment> paid,
                                  List<Transfer> succeeded, List<TransferStep> steps) {
        if (succeeded.stream().noneMatch(transfer -> transfer.getKind() == TransferKind.DISBURSE)) {
            throw new IllegalStateException("성공한 대여 송금이 없는 계약 contractId=" + contractId);
        }
        Map<Long, String> labels = paid.stream().collect(Collectors.toMap(Installment::getId, Installment::getLabel));
        Map<Long, Instant> paidAt = succeeded.stream().filter(transfer -> transfer.getKind() == TransferKind.REPAY)
                .collect(Collectors.toMap(Transfer::getInstallmentId, Transfer::getCompletedAt));
        Map<Long, Map<TransferStepType, TransferStep>> stepsByTransfer = steps.stream().collect(Collectors.groupingBy(
                TransferStep::getTransferId, Collectors.toMap(TransferStep::getType, Function.identity())));
        return new AllPaidEvent(contractId, paidOffAt, paid.stream().mapToLong(Installment::getAmount).sum(),
                paid.stream().map(row -> new PaidInstallment(row.getId(), row.getLabel(), row.getAmount(),
                        required(paidAt.get(row.getId()), "성공한 갚기 없이 갚음인 회차 installmentId=", row.getId())))
                        .toList(),
                succeeded.stream().map(transfer -> toCompleted(transfer, labels,
                        stepsByTransfer.getOrDefault(transfer.getId(), Map.of()))).toList());
    }

    private static CompletedTransfer toCompleted(Transfer transfer, Map<Long, String> labels,
                                                 Map<TransferStepType, TransferStep> steps) {
        long id = transfer.getId();
        TransferStep withdraw = required(steps.get(TransferStepType.WITHDRAW), "성공한 출금이 없는 송금 transferId=", id);
        TransferStep deposit = required(steps.get(TransferStepType.DEPOSIT), "성공한 입금이 없는 송금 transferId=", id);
        String label = transfer.getKind() == TransferKind.DISBURSE ? null
                : required(labels.get(transfer.getInstallmentId()), "갚음이 아닌 회차를 갚은 송금 transferId=", id);
        return new CompletedTransfer(transfer.getKind(), label, transfer.getSenderName(), transfer.getReceiverName(),
                transfer.getAmount(), withdraw.getCompletedAt(), deposit.getCompletedAt(),
                withdraw.getBankTranId(), deposit.getBankTranId());
    }

    private static <T> T required(T value, String message, long id) {
        if (value == null) {
            throw new IllegalStateException(message + id);
        }
        return value;
    }
}
