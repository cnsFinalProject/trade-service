package com.br.trade.service;

import com.br.trade.dto.installment.RemainingInstallmentListResponse;
import com.br.trade.dto.installment.RemainingInstallmentListResponse.Item;
import com.br.trade.dto.installment.RemainingInstallmentListResponse.PendingRepayment;
import com.br.trade.entity.Installment;
import com.br.trade.entity.InstallmentStatus;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferStatus;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** INT-TR-02 / F-CTR-26 · F-CTR-27 · F-AI-04 남은 회차와 결과를 모르는 갚기. */
@Service
@RequiredArgsConstructor
public class InstallmentQueryService {

    private static final List<InstallmentStatus> REMAINING = List.of(InstallmentStatus.SCHEDULED, InstallmentStatus.OVERDUE);

    private final InstallmentRepository installmentRepository;
    private final TransferRepository transferRepository;

    /**
     * 회차와 갚기를 한 트랜잭션에서 읽어 같은 때의 값을 준다. 따로 읽으면 그 사이 끝난 갚기가 둘 다에서 빠지거나 겹친다.
     * DB 기본 설정이 달라도 두 조회가 같은 시점을 보게 격리 수준을 적는다. 회차가 없는 계약은 200에 빈 목록이다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RemainingInstallmentListResponse getRemaining(long contractId) {
        List<Installment> installments =
                installmentRepository.findByContractIdAndStatusInOrderByInstallmentNo(contractId, REMAINING);
        PendingRepayment pending = transferRepository.findPendingRepayment(contractId)
                .map(InstallmentQueryService::toPending)
                .orElse(null);
        return new RemainingInstallmentListResponse(
                installments.stream().mapToLong(Installment::getAmount).sum(),
                installments.stream().map(InstallmentQueryService::toItem).toList(),
                pending);
    }

    private static Item toItem(Installment installment) {
        return new Item(installment.getId(), installment.getLabel(), installment.getDueDate(),
                installment.getAmount(), installment.getStatus());
    }

    private static PendingRepayment toPending(Transfer transfer) {
        return new PendingRepayment(transfer.getInstallmentId(), transfer.getAmount(),
                transfer.getStatus() == TransferStatus.REQUESTED
                        ? PendingRepayment.Status.REQUESTED : PendingRepayment.Status.CONFIRMING);
    }
}
