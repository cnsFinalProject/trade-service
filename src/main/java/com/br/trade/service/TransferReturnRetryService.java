package com.br.trade.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.client.UserClient;
import com.br.trade.dto.user.TransferAccountResponse;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStep;
import com.br.trade.repository.TransferRepository;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * INT-TR-08 / F-TR-22 반환 보류 송금의 재반환.
 * user · 은행 호출이 DB 트랜잭션 안에 들어가지 않게 @Transactional을 걸지 않는다(P1). 저장은 TransferResultService가 한다.
 * 이름 · 핀테크이용번호는 로그에 남기지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TransferReturnRetryService {

    private static final int FINTECH_USE_NUM_LENGTH = 24;

    private final TransferRepository transferRepository;
    private final UserClient userClient;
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

        String fintechUseNum = getPrimaryAccount(transfer, operatorId);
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

    /**
     * 보낸 사람의 지금 주계좌. 받지 못하면 이유와 상관없이 503이다.
     * user의 오류를 그대로 내보내면 admin이 409는 「이미 처리됨」, 403은 「운영자 권한 없음」으로 잘못 읽는다.
     */
    private String getPrimaryAccount(Transfer transfer, long operatorId) {
        String reason;
        try {
            TransferAccountResponse account = userClient.getTransferAccount(transfer.getSenderId());
            String fintechUseNum = account == null ? null : account.fintechUseNum();
            if (StringUtils.hasText(fintechUseNum) && fintechUseNum.length() == FINTECH_USE_NUM_LENGTH) {
                return fintechUseNum;
            }
            reason = "핀테크이용번호가 없거나 24자가 아님";
        } catch (BusinessException e) {
            reason = e.getErrorCode().name();
        } catch (RuntimeException e) {
            // 예외 문장에 응답 내용이 들어갈 수 있어 종류만 남긴다
            reason = e.getClass().getSimpleName();
        }
        log.warn("보낸 사람의 주계좌를 받지 못해 재반환하지 않음 transferId={} operatorId={} {}",
                transfer.getId(), operatorId, reason);
        throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }
}
