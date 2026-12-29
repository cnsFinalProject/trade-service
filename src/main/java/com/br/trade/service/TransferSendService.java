package com.br.trade.service;

import com.br.trade.client.OpenBankingClient;
import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferResult;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferStep;
import com.br.trade.repository.TransferRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 저장된 송금 단계를 은행에 보낸다. 은행을 부르는 동안 트랜잭션이 없어야 해서 @Transactional을 붙이지 않는다(P1). */
@Slf4j
@Service
@RequiredArgsConstructor
public class TransferSendService {

    private final TransferRepository transferRepository;
    private final OpenBankingClient openBankingClient;
    private final ResultClassifier resultClassifier;
    private final TransferResultService transferResultService;

    /**
     * 이미 커밋된 단계를 보내고, 결과를 저장한 뒤 이어지는 단계가 있으면 계속 보낸다. 단계마다 한 번만 보낸다(P2).
     * 예상하지 못한 예외에도 은행을 다시 부르지 않는다. 남은 단계는 1분 작업(TransferRecoveryScheduler)이 결과조회로 이어 간다.
     */
    public void send(TransferStep first) {
        TransferStep step = first;
        while (step != null) {
            try {
                TransferResult result = resultClassifier.classify(step.getType(), call(step));
                step = transferResultService.record(step, result).orElse(null);
            } catch (RuntimeException e) {
                // 예외 문장에 요청 내용이 들어갈 수 있어 종류만 남긴다
                log.error("송금 단계를 처리하다 멈춤 transferId={} stepId={} {}",
                        step.getTransferId(), step.getId(), e.getClass().getSimpleName());
                return;
            }
        }
    }

    /** 거래번호 · 요청 시각 · 금액 · 핀테크이용번호는 단계에 저장된 값을 그대로 넘긴다. */
    private TransferAnswer call(TransferStep step) {
        Transfer transfer = transferRepository.findById(step.getTransferId()).orElseThrow();
        return switch (step.getType()) {
            case WITHDRAW -> openBankingClient.withdraw(step.getBankTranId(), step.getRequestedAt(), transfer.getId(),
                    step.getFintechUseNum(), step.getAmount(), transfer.getSenderId(), transfer.getSenderName(),
                    transfer.getReceiverName(), null);
            case DEPOSIT -> openBankingClient.deposit(step.getBankTranId(), step.getRequestedAt(), transfer.getId(),
                    step.getFintechUseNum(), step.getAmount(), transfer.getSenderId(), transfer.getSenderName(), null);
            case RETURN -> openBankingClient.returnToSender(step.getBankTranId(), step.getRequestedAt(),
                    transfer.getId(), step.getFintechUseNum(), step.getAmount(), transfer.getSenderId(),
                    transfer.getSenderName(), null);
        };
    }
}
