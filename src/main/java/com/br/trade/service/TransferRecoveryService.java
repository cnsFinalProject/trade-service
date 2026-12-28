package com.br.trade.service;

import com.br.trade.client.OpenBankingClient;
import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferOutcome;
import com.br.trade.dto.openbanking.TransferResult;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * F-TR-23 확인 중 송금 정리. 끝나지 않은 송금 한 건을 이어 간다.
 * 은행 호출이 DB 트랜잭션 안에 들어가지 않게 @Transactional을 걸지 않는다(P1). 저장은 TransferResultService가 한다.
 * 이름 · 핀테크이용번호는 로그에 남기지 않는다.
 */
@Slf4j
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

    /**
     * 점검이거나 은행에 안 들어간 입금 · 반환을 새 번호로 다시 보낸다. 그 사이 상태가 바뀌었으면 아무것도 하지 않는다.
     * shortcut: 은행이 열렸는지 묻지 않아 점검 중이면 1분마다 거절 단계가 한 줄씩 는다. 은행 상태조회(INT-OB-05)는 3.6.8에서 더한다.
     */
    public void resend(TransferStep rejected) {
        transferResultService.acceptResend(rejected).ifPresent(step -> {
            log.info("은행에 안 들어간 단계를 새 번호로 다시 보냄 transferId={} stepId={} {} seq={}",
                    step.getTransferId(), step.getId(), step.getType(), step.getSeq());
            transferSendService.send(step);
        });
    }
}
