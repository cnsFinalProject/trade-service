package com.br.trade.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStep;
import com.br.trade.repository.TransferRepository;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

/**
 * INT-TR-08 / F-TR-22 반환 보류 송금의 재반환.
 * user · 은행 호출이 DB 트랜잭션 안에 들어가지 않게 @Transactional을 걸지 않는다(P1). 저장은 TransferResultService가 한다.
 * 이름 · 핀테크이용번호는 로그에 남기지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TransferReturnRetryService {

    private final TransferRepository transferRepository;
    private final PrimaryAccountService primaryAccountService;
    private final TransferResultService transferResultService;
    private final TransferSendService transferSendService;
    /** 스프링 부트의 기본 실행기. TaskExecutor 빈이 여럿이라 이름으로 고른다. */
    private final TaskExecutor applicationTaskExecutor;

    /** 새 반환 단계를 저장하면 접수된 것이다. 은행 결과는 기다리지 않는다. admin은 2초만 기다린다. */
    public void retry(long transferId, long operatorId) {
        Transfer transfer = transferRepository.findById(transferId)
                .orElseThrow(() -> new BusinessException(CommonErrorCode.INVALID_STATE));
        if (transfer.getStatus() != TransferStatus.RETURN_HELD) {
            throw new BusinessException(CommonErrorCode.INVALID_STATE, Map.of("status", transfer.getStatus().name()));
        }

        String fintechUseNum = primaryAccountService.get(transfer.getSenderId(),
                reason -> log.warn("보낸 사람의 주계좌를 받지 못해 재반환하지 않음 transferId={} operatorId={} {}",
                        transferId, operatorId, reason)).fintechUseNum();
        TransferStep step = transferResultService.acceptReturnRetry(transferId, fintechUseNum);
        log.info("재반환 접수 transferId={} stepId={} seq={} operatorId={}",
                transferId, step.getId(), step.getSeq(), operatorId);
        try {
            applicationTaskExecutor.execute(() -> transferSendService.send(step));
        } catch (RuntimeException e) {
            // 이미 커밋돼 접수된 것이라 실패로 답하지 않는다. 남은 단계는 1분 작업(TransferRecoveryScheduler)이 이어 간다
            log.error("재반환을 접수했지만 은행에 보내는 일을 맡기지 못함 transferId={} stepId={} {}",
                    transferId, step.getId(), e.getClass().getSimpleName());
        }
    }
}
