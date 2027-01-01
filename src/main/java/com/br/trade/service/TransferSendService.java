package com.br.trade.service;

import com.br.trade.client.OpenBankingClient;
import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferOutcome;
import com.br.trade.dto.openbanking.TransferResult;
import com.br.trade.dto.transfer.TransferDisburseRequest;
import com.br.trade.dto.transfer.TransferFault;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferStep;
import com.br.trade.repository.TransferRepository;
import com.br.trade.service.TransferFaultService.Armed;
import java.util.Optional;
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
    private final BankStatusService bankStatusService;
    /** local · dev에만 있다. */
    private final Optional<TransferFaultService> transferFaultService;

    /**
     * 새로 접수한 대여 송금을 처음 보낸다. 받는 사람 은행이 점검이면 출금하지 않고, 출금이 점검으로 거절된 것과 같게 끝낸다(F-TR-19).
     * 이미 접수가 커밋돼 예외를 던지지 않는다. 이벤트를 다시 처리해도 중복으로 걸러져 송금이 나가지 않는다.
     */
    public void sendDisbursement(TransferStep withdraw, TransferDisburseRequest request) {
        if (!bankStatusService.isReceiverBankUnderMaintenance(withdraw.getTransferId(), request.receiver())) {
            sendNew(withdraw, request.sender().userId());
            return;
        }
        try {
            transferResultService.record(withdraw, new TransferResult(TransferOutcome.MAINTENANCE, null));
            log.info("받는 은행이 점검이라 출금하지 않음 transferId={} contractId={}",
                    withdraw.getTransferId(), request.contractId());
        } catch (RuntimeException e) {
            // 남은 단계는 1분 작업이 결과조회로 이어 간다. 은행에 없는 번호라 출금 안 됨으로 끝난다
            log.error("받는 은행 점검으로 끝내다 멈춤 transferId={} stepId={} {}",
                    withdraw.getTransferId(), withdraw.getId(), e.getClass().getSimpleName());
        }
    }

    /** 새로 접수한 송금을 처음 보낸다. 보낸 사람이 켜 둔 장애 시연(F-TR-21)이 있으면 꺼내, 이 송금의 고른 단계에만 붙인다. */
    public void sendNew(TransferStep first, long senderId) {
        send(first, takeFault(first, senderId));
    }

    /** 멈춘 송금을 이어서 보낸다. 켜 둔 장애 시연을 꺼내지도 붙이지도 않는다. */
    public void send(TransferStep first) {
        send(first, null);
    }

    /**
     * 이미 커밋된 단계를 보내고, 결과를 저장한 뒤 이어지는 단계가 있으면 계속 보낸다. 단계마다 한 번만 보낸다(P2).
     * 예상하지 못한 예외에도 은행을 다시 부르지 않는다. 남은 단계는 1분 작업(TransferRecoveryScheduler)이 결과조회로 이어 간다.
     */
    private void send(TransferStep first, Armed armed) {
        TransferStep step = first;
        while (step != null) {
            try {
                TransferFault fault = armed != null && armed.step() == step.getType() ? armed.fault() : null;
                TransferResult result = resultClassifier.classify(step.getType(), call(step, fault));
                step = transferResultService.record(step, result).orElse(null);
            } catch (RuntimeException e) {
                // 예외 문장에 요청 내용이 들어갈 수 있어 종류만 남긴다
                log.error("송금 단계를 처리하다 멈춤 transferId={} stepId={} {}",
                        step.getTransferId(), step.getId(), e.getClass().getSimpleName());
                return;
            }
        }
    }

    /** 장애를 꺼내다 실패해도 송금은 장애 없이 보낸다. */
    private Armed takeFault(TransferStep first, long senderId) {
        if (transferFaultService.isEmpty()) {
            return null;
        }
        try {
            return transferFaultService.get().take(senderId, first.getTransferId()).orElse(null);
        } catch (RuntimeException e) {
            log.error("장애 시연을 꺼내지 못해 장애 없이 보냄 transferId={} {}",
                    first.getTransferId(), e.getClass().getSimpleName());
            return null;
        }
    }

    /** 거래번호 · 요청 시각 · 금액 · 핀테크이용번호는 단계에 저장된 값을 그대로 넘긴다. */
    private TransferAnswer call(TransferStep step, TransferFault fault) {
        Transfer transfer = transferRepository.findById(step.getTransferId()).orElseThrow();
        return switch (step.getType()) {
            case WITHDRAW -> openBankingClient.withdraw(step.getBankTranId(), step.getRequestedAt(), transfer.getId(),
                    step.getFintechUseNum(), step.getAmount(), transfer.getSenderId(), transfer.getSenderName(),
                    transfer.getReceiverName(), fault);
            case DEPOSIT -> openBankingClient.deposit(step.getBankTranId(), step.getRequestedAt(), transfer.getId(),
                    step.getFintechUseNum(), step.getAmount(), transfer.getSenderId(), transfer.getSenderName(), fault);
            case RETURN -> openBankingClient.returnToSender(step.getBankTranId(), step.getRequestedAt(),
                    transfer.getId(), step.getFintechUseNum(), step.getAmount(), transfer.getSenderId(),
                    transfer.getSenderName(), fault);
        };
    }
}
