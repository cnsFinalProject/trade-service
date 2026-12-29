package com.br.trade.dto.installment;

import com.br.trade.dto.transfer.TransferStatusResponse;
import com.br.trade.entity.InstallmentStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * API-TR-03 응답.
 *
 * @param paid             갚은 회차의 합
 * @param remaining        안 갚은 회차의 합. 대체된 회차는 어느 합에도 없다
 * @param pendingRepayment 결과가 아직 정해지지 않은 갚기. 없으면 null
 */
public record InstallmentListResponse(long principal, long paid, long remaining, List<Item> installments,
                                      TransferStatusResponse pendingRepayment, Instant disbursedAt) {

    /** 대여 송금이 끝나기 전. */
    public static final InstallmentListResponse EMPTY = new InstallmentListResponse(0, 0, 0, List.of(), null, null);

    public record Item(long installmentId, String label, LocalDate dueDate, long amount, InstallmentStatus status,
                       long overdueDays, Instant paidAt, boolean payable) {
    }
}
