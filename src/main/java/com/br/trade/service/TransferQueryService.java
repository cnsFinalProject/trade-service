package com.br.trade.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.dto.transfer.TransferRecordListResponse;
import com.br.trade.dto.transfer.TransferRecordResponse;
import com.br.trade.dto.transfer.TransferStatusResponse;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepStatus;
import com.br.trade.entity.TransferStepType;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferStepRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회원이 보는 송금 조회. 당사자는 송금에 저장된 두 사람으로 보고 trade DB만 읽는다.
 * 송금과 단계를 같은 시점으로 읽는 이유는 {@link InstallmentQueryService#getRemaining}과 같다.
 */
@Service
@RequiredArgsConstructor
public class TransferQueryService {

    private final TransferRepository transferRepository;
    private final TransferStepRepository stepRepository;

    /** API-TR-05 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TransferStatusResponse getTransfer(long transferId, long userId) {
        return toStatus(transferRepository.findById(transferId), userId);
    }

    /** API-TR-13. 대여 송금은 EVT-02를 받기 전이면 아직 없다. 앱은 이때의 404를 처리 중으로 본다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TransferStatusResponse getTransferByRequestNo(String requestNo, long userId) {
        return toStatus(transferRepository.findByRequestNo(requestNo), userId);
    }

    /**
     * API-TR-06. 기록이 없으면 누구에게나 빈 목록이다. 실패한 송금은 보낸 사람에게만 준다.
     * 당사자는 실패한 것을 빼기 전에 본다. 뺀 뒤에 보면 실패한 송금만 있는 계약의 받는 사람이 당사자가 아닌 것이 된다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TransferRecordListResponse getTransfers(long contractId, long userId) {
        List<Transfer> transfers = transferRepository.findByContractIdOrderByRequestedAtAscIdAsc(contractId);
        if (!transfers.isEmpty() && transfers.stream().noneMatch(transfer -> isParty(transfer, userId))) {
            throw new BusinessException(CommonErrorCode.NOT_PARTY);
        }
        List<Transfer> visible = transfers.stream()
                .filter(transfer -> transfer.getStatus() != TransferStatus.FAILED || transfer.getSenderId() == userId)
                .toList();
        Map<Long, Instant> withdrawnAt = findWithdrawnAt(visible);
        return new TransferRecordListResponse(visible.stream()
                .map(transfer -> TransferRecordResponse.of(transfer, withdrawnAt.get(transfer.getId()), userId))
                .toList());
    }

    private Map<Long, Instant> findWithdrawnAt(List<Transfer> transfers) {
        if (transfers.isEmpty()) {
            return Map.of();
        }
        return stepRepository.findByTransferIdInAndStatus(
                        transfers.stream().map(Transfer::getId).toList(), TransferStepStatus.SUCCEEDED).stream()
                .filter(step -> step.getType() == TransferStepType.WITHDRAW)
                .collect(Collectors.toMap(TransferStep::getTransferId, TransferStep::getCompletedAt));
    }

    private TransferStatusResponse toStatus(Optional<Transfer> found, long userId) {
        Transfer transfer = found.orElseThrow(() -> new BusinessException(TradeErrorCode.TRANSFER_NOT_FOUND));
        if (!isParty(transfer, userId)) {
            throw new BusinessException(CommonErrorCode.NOT_PARTY);
        }
        Instant withdrawnAt = stepRepository.findSucceededWithdrawal(transfer.getId())
                .map(TransferStep::getCompletedAt).orElse(null);
        return TransferStatusResponse.of(transfer, withdrawnAt, userId);
    }

    private static boolean isParty(Transfer transfer, long userId) {
        return transfer.getSenderId() == userId || transfer.getReceiverId() == userId;
    }
}
