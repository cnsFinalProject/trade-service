package com.br.trade.service;

import com.br.common.event.EventPublisher;
import com.br.common.persistence.Auditor;
import com.br.common.persistence.ConditionalUpdate;
import com.br.trade.dto.openbanking.TransferOutcome;
import com.br.trade.dto.openbanking.TransferResult;
import com.br.trade.dto.transfer.ScheduleItem;
import com.br.trade.entity.Installment;
import com.br.trade.entity.InstallmentStatus;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepStatus;
import com.br.trade.entity.TransferStepType;
import com.br.trade.event.AllPaidEvent;
import com.br.trade.event.RepaymentRecordedEvent;
import com.br.trade.event.SignalEvent;
import com.br.trade.event.TransferResultEvent;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferStepRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 은행에 보낸 단계의 결과를 저장하고 송금을 다음 단계로 넘긴다. 반환 보류의 재반환 접수도 여기서 한다. 은행은 부르지 않는다. 이름 · 핀테크이용번호는 로그에 남기지 않는다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class TransferResultService {

    /** 대여 송금이 만드는 첫 일정의 계약 버전. */
    private static final int FIRST_CONTRACT_VERSION = 1;
    /** 결과를 저장할 수 있는 송금 상태. 끝났거나 반환 보류인 송금은 바꾸지 않는다. 반환 보류에서 나가는 길은 acceptReturnRetry 하나다. */
    private static final List<TransferStatus> IN_PROGRESS = List.of(TransferStatus.REQUESTED, TransferStatus.UNKNOWN);

    private final TransferRepository transferRepository;
    private final TransferStepRepository stepRepository;
    private final InstallmentRepository installmentRepository;
    private final BankTranIdGenerator bankTranIdGenerator;
    private final EventPublisher eventPublisher;
    private final JsonMapper jsonMapper;

    /**
     * 단계의 결과를 저장한다. 이어서 보낼 단계가 생겼으면 그 단계를, 없으면 빈 값을 준다. 은행은 이 트랜잭션이 커밋된 뒤에 부른다(P1).
     * P4: 단계와 송금을 조건부로만 바꾼다. 이미 확정된 단계면 다른 곳에서 먼저 처리한 것이라 아무것도 하지 않는다.
     * 단계는 바뀌었는데 송금이 안 바뀌면 예외로 모두 되돌린다.
     */
    @Transactional
    public Optional<TransferStep> record(TransferStep step, TransferResult result) {
        Transfer transfer = transferRepository.findByIdForUpdate(step.getTransferId()).orElseThrow();
        int finished = stepRepository.finish(
                step.getId(), stepStatus(result.outcome()), result.completedAt(), Auditor.current());
        if (finished == 0) {
            log.warn("이미 확정된 단계라 결과를 저장하지 않음 transferId={} stepId={}", transfer.getId(), step.getId());
            return Optional.empty();
        }
        return switch (step.getType()) {
            case WITHDRAW -> afterWithdraw(transfer, result);
            case DEPOSIT -> afterDeposit(transfer, step, result);
            case RETURN -> {
                afterReturn(transfer, result);
                yield Optional.empty();
            }
        };
    }

    /**
     * INT-TR-08: 반환 보류인 송금의 새 반환 단계를 저장하고 돌려준다. 은행은 이 트랜잭션이 커밋된 뒤에 부른다(P1).
     * P4: 송금을 잠그고 RETURN_HELD일 때만 바꾼다. 아니면 409다. 앱에 계속 「확인 중」으로 보여야 해서 REQUESTED가 아니라 UNKNOWN이다.
     * P5: 송금에 저장된 보낸 사람의 핀테크이용번호와 거절된 반환 단계는 고치지 않는다.
     */
    @Transactional
    public TransferStep acceptReturnRetry(long transferId, String fintechUseNum) {
        Transfer transfer = transferRepository.findByIdForUpdate(transferId).orElseThrow();
        requireChanged(transfer, TransferStatus.UNKNOWN, transferRepository.changeStatus(
                transferId, List.of(TransferStatus.RETURN_HELD), TransferStatus.UNKNOWN, Auditor.current()));
        return saveStep(transfer, TransferStepType.RETURN, stepRepository.findLastReturnSeq(transferId) + 1, fintechUseNum);
    }

    /**
     * F-TR-23: 은행에 안 들어간 입금 · 반환을 새 단계 · 새 거래번호로 저장하고 돌려준다. 은행은 이 트랜잭션이 커밋된 뒤에 부른다(P1).
     * P4: 송금을 잠그고, 아직 REQUESTED이며 rejected가 여전히 마지막 단계일 때만 저장한다. 아니면 빈 값이다. 송금 상태는 그대로다.
     * P5: 거절된 단계는 고치지 않는다. 재반환은 송금에 저장된 계좌가 아니라 누른 때의 주계좌로 가던 것이라 단계의 핀테크이용번호를 쓴다.
     */
    @Transactional
    public Optional<TransferStep> acceptResend(TransferStep rejected) {
        Transfer transfer = transferRepository.findByIdForUpdate(rejected.getTransferId()).orElseThrow();
        if (transfer.getStatus() != TransferStatus.REQUESTED) {
            return Optional.empty();
        }
        return stepRepository.findFirstByTransferIdOrderByIdDesc(transfer.getId())
                .filter(last -> last.getId().equals(rejected.getId()) && last.getStatus() == TransferStepStatus.REJECTED)
                .map(last -> saveStep(transfer, last.getType(), last.getSeq() + 1, last.getFintechUseNum()));
    }

    /** 운영자에게 알렸다고 저장한다. 이미 알린 단계면 false다. */
    @Transactional
    public boolean markAlerted(long stepId, Instant alertedAt) {
        return stepRepository.markAlerted(stepId, alertedAt, Auditor.current()) == 1;
    }

    private Optional<TransferStep> afterWithdraw(Transfer transfer, TransferResult result) {
        return switch (result.outcome()) {
            case SUCCEEDED -> {
                changeStatus(transfer, TransferStatus.REQUESTED);
                yield Optional.of(saveStep(transfer, TransferStepType.DEPOSIT, 1, transfer.getReceiverFintechUseNum()));
            }
            case REJECTED, MAINTENANCE, NOT_RECEIVED -> {
                fail(transfer, withdrawFailureCode(result));
                yield Optional.empty();
            }
            case UNKNOWN -> {
                changeStatus(transfer, TransferStatus.UNKNOWN);
                yield Optional.empty();
            }
        };
    }

    private Optional<TransferStep> afterDeposit(Transfer transfer, TransferStep deposit, TransferResult result) {
        switch (result.outcome()) {
            case SUCCEEDED -> {
                settle(transfer, TransferStatus.SUCCEEDED, null, result.completedAt());
                if (transfer.getKind() == TransferKind.REPAY) {
                    completeRepayment(transfer, deposit, result.completedAt());
                } else {
                    completeDisbursement(transfer, result.completedAt());
                }
            }
            case REJECTED -> {
                changeStatus(transfer, TransferStatus.REQUESTED);
                log.warn("입금이 거절돼 보낸 사람에게 반환함 transferId={} contractId={} bank_rsp_code={}",
                        transfer.getId(), transfer.getContractId(), result.bankRspCode());
                // 입금 거절과 함께 저장한다. 반환 줄이 없는 거절 입금은 다시 보낼 입금으로 읽힌다(findResendable)
                return Optional.of(saveStep(transfer, TransferStepType.RETURN, 1, transfer.getSenderFintechUseNum()));
            }
            case MAINTENANCE, NOT_RECEIVED -> {
                // 1분 작업이 새 번호로 다시 보낸다(acceptResend)
                changeStatus(transfer, TransferStatus.REQUESTED);
                log.warn("입금이 은행에 들어가지 않음. 돈은 약정계좌에 있음 transferId={} contractId={} {}",
                        transfer.getId(), transfer.getContractId(), result.outcome());
            }
            case UNKNOWN -> changeStatus(transfer, TransferStatus.UNKNOWN);
        }
        return Optional.empty();
    }

    /** 반환은 자동으로 다시 하지 않는다. 다시 보낼지는 거절이면 운영자(INT-TR-08), 안 들어갔으면 1분 작업(TransferRecoveryService)이 정한다. */
    private void afterReturn(Transfer transfer, TransferResult result) {
        switch (result.outcome()) {
            case SUCCEEDED -> fail(transfer, TransferFailureCode.DEPOSIT_REJECTED_RETURNED);
            case REJECTED -> {
                changeStatus(transfer, TransferStatus.RETURN_HELD);
                log.error("반환이 거절돼 보류함. 돈은 약정계좌에 있음 transferId={} contractId={} bank_rsp_code={}",
                        transfer.getId(), transfer.getContractId(), result.bankRspCode());
            }
            case MAINTENANCE, NOT_RECEIVED -> {
                changeStatus(transfer, TransferStatus.REQUESTED);
                log.warn("반환이 은행에 들어가지 않음. 돈은 약정계좌에 있음 transferId={} contractId={} {}",
                        transfer.getId(), transfer.getContractId(), result.outcome());
            }
            case UNKNOWN -> changeStatus(transfer, TransferStatus.UNKNOWN);
        }
    }

    /** P1: 이어서 보낼 단계를 은행을 부르기 전에 저장한다. */
    private TransferStep saveStep(Transfer transfer, TransferStepType type, int seq, String fintechUseNum) {
        return stepRepository.save(TransferStep.builder()
                .transferId(transfer.getId())
                .type(type)
                .seq(seq)
                .bankTranId(bankTranIdGenerator.next())
                .fintechUseNum(fintechUseNum)
                .amount(transfer.getAmount())
                // DB 칸이 밀리초까지라 돌려주는 값도 저장된 값과 같게 맞춘다
                .requestedAt(Instant.now().truncatedTo(ChronoUnit.MILLIS))
                .build());
    }

    /** 입금까지 끝난 대여 송금. 송금 상태와 같은 트랜잭션에 회차 · EVT-03을 저장한다. */
    private void completeDisbursement(Transfer transfer, Instant depositedAt) {
        ScheduleItem[] schedule = jsonMapper.readValue(transfer.getSchedule(), ScheduleItem[].class);
        List<Installment> installments = new ArrayList<>();
        for (ScheduleItem item : schedule) {
            installments.add(Installment.builder()
                    .contractId(transfer.getContractId())
                    .contractVersion(FIRST_CONTRACT_VERSION)
                    .contractNo(transfer.getContractNo())
                    .installmentNo(installments.size() + 1)
                    .label(item.label())
                    .dueDate(item.dueDate())
                    .principal(item.amount())
                    .interest(0)
                    .build());
        }
        installmentRepository.saveAll(installments);
        publish(transfer, TransferResultEvent.TOPIC, TransferResultEvent.succeeded(
                transfer.getRequestNo(), transfer.getId(), transfer.getContractId(), depositedAt));
    }

    /**
     * 입금까지 끝난 갚기. 송금 상태와 같은 트랜잭션에 회차 갚음 · EVT-08 · 알림 신호를 저장한다. 마지막 회차면 완납(EVT-09)도 저장한다.
     * P4: 회차를 못 바꾸면(이미 갚았거나 대체됨) 예외로 모두 되돌린다.
     */
    private void completeRepayment(Transfer transfer, TransferStep deposit, Instant depositedAt) {
        long installmentId = transfer.getInstallmentId();
        ConditionalUpdate.require(installmentRepository.markPaid(installmentId, Auditor.current()),
                () -> installmentRepository.findStatus(installmentId).orElse(null));
        log.info("회차 갚음 installmentId={} contractId={} transferId={}",
                installmentId, transfer.getContractId(), transfer.getId());
        TransferStep withdraw = stepRepository.findSucceededWithdrawal(transfer.getId()).orElseThrow(
                () -> new IllegalStateException("성공한 출금 없이 입금이 끝난 갚기 transferId=" + transfer.getId()));
        List<Installment> installments = installmentRepository
                .findByContractIdOrderByDueDateAscContractVersionAscInstallmentNoAsc(transfer.getContractId());
        List<Installment> unpaid = installments.stream()
                .filter(row -> InstallmentQueryService.REMAINING.contains(row.getStatus())).toList();
        publish(transfer, RepaymentRecordedEvent.TOPIC, RepaymentRecordedEvent.of(transfer,
                installmentRepository.findById(installmentId).orElseThrow(), unpaid, depositedAt,
                withdraw.getBankTranId(), deposit.getBankTranId()));
        if (unpaid.isEmpty()) {
            publishAllPaid(transfer, installments, depositedAt);
        } else {
            publish(transfer, SignalEvent.TOPIC, SignalEvent.ofRepayment(SignalEvent.Type.REPAID, transfer));
        }
    }

    /** 마지막 회차까지 다 갚음. REPAID 대신 FULLY_PAID를 보낸다. 앞선 기록이 어긋나 있으면 예외로 모두 되돌린다. */
    private void publishAllPaid(Transfer lastRepayment, List<Installment> installments, Instant depositedAt) {
        long contractId = lastRepayment.getContractId();
        List<Transfer> succeeded = transferRepository
                .findByContractIdAndStatusOrderByCompletedAtAscIdAsc(contractId, TransferStatus.SUCCEEDED);
        List<TransferStep> steps = stepRepository.findByTransferIdInAndStatus(
                succeeded.stream().map(Transfer::getId).toList(), TransferStepStatus.SUCCEEDED);
        List<Installment> paid = installments.stream()
                .filter(row -> row.getStatus() == InstallmentStatus.PAID).toList();
        publish(lastRepayment, AllPaidEvent.TOPIC, AllPaidEvent.of(contractId, depositedAt, paid, succeeded, steps));
        publish(lastRepayment, SignalEvent.TOPIC, SignalEvent.fullyPaid(lastRepayment));
    }

    /** 돈이 빠지지 않았거나 보낸 사람에게 돌아간 것이 확실할 때만 부른다. 갚기의 회차는 그대로 두어 다시 갚을 수 있다. */
    private void fail(Transfer transfer, TransferFailureCode failureCode) {
        settle(transfer, TransferStatus.FAILED, failureCode, null);
        if (transfer.getKind() == TransferKind.REPAY) {
            publish(transfer, SignalEvent.TOPIC, SignalEvent.ofRepayment(
                    failureCode == TransferFailureCode.DEPOSIT_REJECTED_RETURNED
                            ? SignalEvent.Type.REPAY_RETURNED : SignalEvent.Type.REPAY_FAILED, transfer));
        } else {
            publish(transfer, TransferResultEvent.TOPIC, TransferResultEvent.failed(
                    transfer.getRequestNo(), transfer.getId(), transfer.getContractId(), failureCode));
        }
    }

    private void settle(Transfer transfer, TransferStatus to, TransferFailureCode failureCode, Instant completedAt) {
        requireChanged(transfer, to,
                transferRepository.settle(transfer.getId(), to, failureCode, completedAt, Auditor.current()));
    }

    private void changeStatus(Transfer transfer, TransferStatus to) {
        requireChanged(transfer, to,
                transferRepository.changeStatus(transfer.getId(), IN_PROGRESS, to, Auditor.current()));
    }

    private void requireChanged(Transfer transfer, TransferStatus to, int changed) {
        ConditionalUpdate.require(changed, () -> transferRepository.findStatus(transfer.getId()).orElse(null));
        log.info("송금 상태 transferId={} contractId={} {} → {}",
                transfer.getId(), transfer.getContractId(), transfer.getStatus(), to);
    }

    private void publish(Transfer transfer, String topic, Object event) {
        eventPublisher.publish(topic, String.valueOf(transfer.getContractId()), event);
    }

    private static TransferStepStatus stepStatus(TransferOutcome outcome) {
        return switch (outcome) {
            case SUCCEEDED -> TransferStepStatus.SUCCEEDED;
            case REJECTED, MAINTENANCE, NOT_RECEIVED -> TransferStepStatus.REJECTED;
            case UNKNOWN -> TransferStepStatus.UNKNOWN;
        };
    }

    private static TransferFailureCode withdrawFailureCode(TransferResult result) {
        if (result.outcome() == TransferOutcome.MAINTENANCE) {
            return TransferFailureCode.BANK_MAINTENANCE;
        }
        if (result.bankRspCode() == null) {
            // TODO(결정필요): 요청이 은행에 안 들어간 출금(NOT_RECEIVED)의 failureCode가 명세에 없다
            return null;
        }
        return switch (result.bankRspCode()) {
            case "422" -> TransferFailureCode.INSUFFICIENT_BALANCE;
            case "429" -> TransferFailureCode.DAILY_LIMIT_EXCEEDED;
            case "423" -> TransferFailureCode.ACCOUNT_SUSPENDED;
            case "410" -> TransferFailureCode.ACCOUNT_CLOSED;
            // TODO(결정필요): 은행에 계좌가 없는 출금(404)의 failureCode가 명세에 없다
            default -> null;
        };
    }
}
