package com.br.trade.service;

import com.br.trade.client.OpenBankingClient;
import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferOutcome;
import com.br.trade.dto.openbanking.TransferResult;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * F-TR-23 확인 중 송금 정리. 끝나지 않은 송금 한 건을 이어 간다.
 * 은행 호출이 DB 트랜잭션 안에 들어가지 않게 @Transactional을 걸지 않는다(P1). 저장은 TransferResultService가 한다.
 */
@Service
@RequiredArgsConstructor
public class TransferRecoveryService {

    private final OpenBankingClient openBankingClient;
    private final ResultClassifier resultClassifier;
    private final TransferResultService transferResultService;
    private final TransferSendService transferSendService;

    /** 결과를 모르는 단계를 다시 보내지 않고 조회로 확정한다(P2). 이어서 보낼 단계가 나오면 보낸다. */
    public void confirm(TransferStep step) {
        TransferAnswer answer = openBankingClient.inquireResult(
                step.getType(), step.getBankTranId(), step.getRequestedAt(), step.getAmount());
        TransferResult result = resultClassifier.classifyResult(step.getType(), answer);
        if (result.outcome() == TransferOutcome.UNKNOWN && step.getStatus() == TransferStepStatus.UNKNOWN) {
            return; // 바뀐 것이 없는데 저장하면 상태 로그가 1분마다 쌓인다
        }
        transferResultService.record(step, result).ifPresent(transferSendService::send);
    }
}
