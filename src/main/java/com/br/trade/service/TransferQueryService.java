package com.br.trade.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.dto.transfer.TransferStatusResponse;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferStep;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferStepRepository;
import java.time.Instant;
import java.util.Optional;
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
