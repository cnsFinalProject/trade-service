package com.br.trade.dto.installment;

import com.br.trade.entity.InstallmentStatus;
import java.time.LocalDate;
import java.util.List;

/**
 * INT-TR-02 응답.
 *
 * @param remaining        items의 amount 합
 * @param pendingRepayment 결과가 아직 정해지지 않은 갚기. 없으면 null
 */
public record RemainingInstallmentListResponse(long remaining, List<Item> items, PendingRepayment pendingRepayment) {

    public record Item(long installmentId, String label, LocalDate dueDate, long amount, InstallmentStatus status) {
    }

    public record PendingRepayment(long installmentId, long amount, Status status) {

        /** 앱에 보이는 송금 상태(명세 코드 정의 transfer.status, 앱) 중 진행 중인 것 */
        public enum Status {
            REQUESTED,
            CONFIRMING
        }
    }
}
