package com.br.trade.dto.admin;

import com.br.trade.entity.InstallmentStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * INT-TR-10 응답. 대여 송금이 성공하기 전이면 금액 셋과 disbursedAt이 null이다. 0으로 주면 다 갚은 계약처럼 읽힌다.
 *
 * @param disburseRequestNo 가장 최근 대여 송금의 요청번호. 실패한 것도 준다
 */
public record AdminInstallmentListResponse(Long principal, Long paid, Long remaining, Instant disbursedAt,
                                           String disburseRequestNo, List<Item> installments) {

    public static AdminInstallmentListResponse beforeDisbursed(String disburseRequestNo) {
        return new AdminInstallmentListResponse(null, null, null, null, disburseRequestNo, List.of());
    }

    /**
     * @param paidAt    성공한 갚기가 끝난 시각
     * @param requestNo 이 회차의 가장 최근 갚기의 요청번호. 실패하거나 확인 중인 것도 준다
     */
    public record Item(String label, LocalDate dueDate, long amount, Instant paidAt, InstallmentStatus status,
                       String requestNo) {
    }
}
