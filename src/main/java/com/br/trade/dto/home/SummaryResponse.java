package com.br.trade.dto.home;

import com.br.trade.entity.InstallmentStatus;
import java.time.LocalDate;
import java.util.List;

/**
 * API-TR-01 응답.
 *
 * @param toReceive 내가 빌려준 계약의 남은 돈 합
 * @param toRepay   내가 빌린 계약의 남은 돈 합
 */
public record SummaryResponse(long toReceive, long toRepay, List<Contract> contracts) {

    public enum Role {
        LENDER,
        BORROWER
    }

    /**
     * @param nextDueDate 안 갚은 첫 회차(연체 포함)의 상환일. 다 갚았으면 nextAmount와 함께 null
     * @param overdueDays 가장 오래 밀린 회차의 연체 일수. 없으면 0
     */
    public record Contract(long contractId, Role myRole, long remaining, LocalDate nextDueDate, Long nextAmount,
                           boolean overdue, long overdueDays, List<Item> installments) {
    }

    public record Item(long installmentId, String label, LocalDate dueDate, long amount, InstallmentStatus status) {
    }
}
