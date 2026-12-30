package com.br.trade.service;

import com.br.common.error.BusinessException;
import com.br.trade.dto.admin.AdminInstallmentListResponse;
import com.br.trade.dto.admin.AdminTransferResponse;
import com.br.trade.dto.admin.TransferIssueListResponse;
import com.br.trade.dto.admin.TransferIssueListResponse.Item;
import com.br.trade.dto.admin.TransferIssueListResponse.Type;
import com.br.trade.entity.Installment;
import com.br.trade.entity.InstallmentStatus;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 관리자용 조회. 당사자를 따지지 않고 trade DB만 읽는다. */
@Service
@RequiredArgsConstructor
public class AdminQueryService {

    /** 은행 거절 코드는 DB에 없어 고정 문구를 준다. */
    private static final String RETURN_HELD_REASON = "반환이 거절됨";

    private static final String DELAYED_REASON = "30분 넘게 확인 중";

    private final TransferRepository transferRepository;
    private final InstallmentRepository installmentRepository;

    /** INT-TR-05 / F-ADM-05. 대여 송금과 갚기를 모두 찾는다. */
    @Transactional(readOnly = true)
    public AdminTransferResponse getTransfer(String requestNo) {
        return transferRepository.findByRequestNo(requestNo).map(AdminTransferResponse::of)
                .orElseThrow(() -> new BusinessException(TradeErrorCode.TRANSFER_NOT_FOUND));
    }

    /** INT-TR-06 / F-ADM-06. since가 null이면 전체를 준다. 두 조회 사이에 상태가 바뀐 송금이 빠지거나 두 번 나오지 않게 한 트랜잭션에서 읽는다. */
    @Transactional(readOnly = true)
    public TransferIssueListResponse getTransferIssues(Instant since) {
        Instant now = Instant.now();
        Instant from = since == null ? Instant.EPOCH : since;
        Stream<Item> held = transferRepository.findHeldReturns(from).stream()
                .map(row -> new Item(Type.RETURN_HELD, row.getTransferId(), row.getRequestNo(), row.getKind(),
                        row.getSince(), elapsedSeconds(row.getSince(), now), RETURN_HELD_REASON));
        Stream<Item> delayed = transferRepository
                .findDelayed(from, now.minus(TransferRecoveryService.DELAYED_AFTER)).stream()
                .map(row -> new Item(Type.DELAYED, row.getTransferId(), row.getRequestNo(), row.getKind(),
                        row.getSince(), elapsedSeconds(row.getSince(), now), DELAYED_REASON));
        return new TransferIssueListResponse(Stream.concat(held, delayed)
                .sorted(Comparator.comparing(Item::since).thenComparing(Item::transferId))
                .toList());
    }

    /**
     * INT-TR-10 / F-ADM-04. 없는 계약도 대여 송금 전과 같은 응답이다. 계약이 있는지는 contract만 안다.
     * 송금과 회차를 같은 시점으로 읽는 이유는 {@link InstallmentQueryService#getRemaining}과 같다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AdminInstallmentListResponse getInstallments(long contractId) {
        String disburseRequestNo = null;
        Transfer disbursement = null;
        Map<Long, String> requestNos = new HashMap<>();
        Map<Long, Instant> paidAt = new HashMap<>();
        // 요청한 순서로 읽으므로 마지막에 남는 번호가 가장 최근 것이다
        for (Transfer transfer : transferRepository.findByContractIdOrderByRequestedAtAscIdAsc(contractId)) {
            boolean succeeded = transfer.getStatus() == TransferStatus.SUCCEEDED;
            if (transfer.getKind() == TransferKind.DISBURSE) {
                disburseRequestNo = transfer.getRequestNo();
                if (succeeded) {
                    disbursement = transfer;
                }
            } else {
                requestNos.put(transfer.getInstallmentId(), transfer.getRequestNo());
                if (succeeded) {
                    paidAt.put(transfer.getInstallmentId(), transfer.getCompletedAt());
                }
            }
        }
        if (disbursement == null) {
            return AdminInstallmentListResponse.beforeDisbursed(disburseRequestNo);
        }
        List<Installment> installments = installmentRepository
                .findByContractIdOrderByDueDateAscContractVersionAscInstallmentNoAsc(contractId);
        return new AdminInstallmentListResponse(
                disbursement.getAmount(),
                InstallmentQueryService.sum(installments, List.of(InstallmentStatus.PAID)),
                InstallmentQueryService.sum(installments, InstallmentQueryService.REMAINING),
                disbursement.getCompletedAt(),
                disburseRequestNo,
                installments.stream()
                        .filter(row -> row.getStatus() != InstallmentStatus.SUPERSEDED)
                        .map(row -> new AdminInstallmentListResponse.Item(row.getLabel(), row.getDueDate(),
                                row.getAmount(), paidAt.get(row.getId()), row.getStatus(), requestNos.get(row.getId())))
                        .toList());
    }

    private static long elapsedSeconds(Instant since, Instant now) {
        // DB와 서버의 시계가 어긋나면 음수가 될 수 있다
        return Math.max(0, Duration.between(since, now).toSeconds());
    }
}
