package com.br.trade.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.event.EventPublisher;
import com.br.common.event.ProcessedEvents;
import com.br.common.persistence.Auditor;
import com.br.common.persistence.ConditionalUpdate;
import com.br.trade.dto.transfer.ScheduleItem;
import com.br.trade.dto.transfer.TransferDisburseRequest;
import com.br.trade.dto.transfer.TransferRepayRequest;
import com.br.trade.entity.Installment;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepType;
import com.br.trade.event.TransferResultEvent;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferStepRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 송금 접수. 이름 · 핀테크이용번호는 로그에 남기지 않는다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class TransferService {

    /** tb_rpmt_inst_d.inst_indct_nm의 CHECK(ck_rpmt_inst_indct)와 같은 모양이다. */
    private static final Pattern LABEL = Pattern.compile("[1-9][0-9]*(-[1-9][0-9]*)*");
    private static final int LABEL_MAX_LENGTH = 20;
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final InstallmentRepository installmentRepository;
    private final TransferRepository transferRepository;
    private final TransferStepRepository stepRepository;
    private final BankTranIdGenerator bankTranIdGenerator;
    private final EventPublisher eventPublisher;
    private final ProcessedEvents processedEvents;
    private final JsonMapper jsonMapper;

    /** 이벤트로 온 대여 송금을 접수한다. 이미 처리한 이벤트면 빈 값이다. 처리 기록과 접수는 한 트랜잭션이다. */
    @Transactional
    public Optional<TransferStep> acceptDisbursement(ConsumerRecord<?, ?> record, TransferDisburseRequest request) {
        return processedEvents.firstTime(record) ? acceptDisbursement(request) : Optional.empty();
    }

    /**
     * 대여 송금을 접수한다. 새로 만들었으면 보낼 출금 단계를, 이미 있던 요청이거나 보낼 수 없는 요청이면 빈 값을 준다.
     * 빈 값이면 부르는 쪽은 은행을 부르지 않는다.
     * 중복 검사가 일정 검사보다 먼저다. 진행 중인 송금이 있는데 실패를 알리면 contract가 계약을 되돌린다.
     * P1: 은행을 부르기 전에 송금과 출금 단계를 함께 저장한다. 은행은 이 트랜잭션이 커밋된 뒤에 부른다.
     * P3: 같은 요청은 한 번만 만든다. 동시에 와서 유일 제약에 걸리면 예외를 그대로 올려 모두 되돌린다.
     * 같은 트랜잭션에서는 먼저 저장된 줄이 안 보일 수 있어 다시 읽지 않는다. 다시 부르면 앞의 두 검사에서 걸러진다.
     */
    @Transactional
    public Optional<TransferStep> acceptDisbursement(TransferDisburseRequest request) {
        String schedule = jsonMapper.writeValueAsString(request.schedule());
        Optional<Transfer> sameKey =
                transferRepository.findBySenderIdAndIdemKey(request.sender().userId(), request.idemKey());
        if (sameKey.isPresent()) {
            if (!isSameContent(sameKey.get(), request, schedule)) {
                log.error("같은 멱등 키로 내용이 다른 대여 송금이 옴. 새로 만들지 않음 transferId={} contractId={}",
                        sameKey.get().getId(), request.contractId());
            }
            return Optional.empty();
        }

        Optional<Transfer> active = transferRepository.findActiveDisbursement(request.contractId());
        if (active.isPresent()) {
            log.error("실패하지 않은 대여 송금이 있는 계약에 다른 멱등 키로 또 옴. 새로 만들지 않음 transferId={} contractId={}",
                    active.get().getId(), request.contractId());
            return Optional.empty();
        }

        String scheduleError = findScheduleError(request.schedule(), request.amount());
        if (scheduleError != null) {
            log.error("대여 송금 일정이 잘못돼 송금을 만들지 않음 contractId={} 이유={}", request.contractId(), scheduleError);
            publishFailed(request, null, null);
            return Optional.empty();
        }

        String bankTranId = bankTranIdGenerator.next();
        // DB 칸이 밀리초까지라 돌려주는 값도 저장된 값과 같게 맞춘다
        Instant requestedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Transfer transfer = transferRepository.save(Transfer.builder()
                .requestNo(request.requestNo())
                .idemKey(request.idemKey())
                .contractId(request.contractId())
                .contractNo(request.contractNo())
                .kind(TransferKind.DISBURSE)
                .senderId(request.sender().userId())
                .receiverId(request.receiver().userId())
                .senderName(request.sender().name())
                .receiverName(request.receiver().name())
                .senderFintechUseNum(request.sender().fintechUseNum())
                .receiverFintechUseNum(request.receiver().fintechUseNum())
                .amount(request.amount())
                .schedule(schedule)
                .requestedAt(requestedAt)
                .build());
        if (request.sender().fintechUseNum().equals(request.receiver().fintechUseNum())) {
            ConditionalUpdate.require(
                    transferRepository.settle(transfer.getId(), TransferStatus.FAILED,
                            TransferFailureCode.SAME_ACCOUNT, null, Auditor.current()),
                    () -> transferRepository.findStatus(transfer.getId()).orElse(null));
            publishFailed(request, transfer.getId(), TransferFailureCode.SAME_ACCOUNT);
            log.warn("보내는 계좌와 받는 계좌가 같아 송금하지 않음 transferId={} contractId={}",
                    transfer.getId(), request.contractId());
            return Optional.empty();
        }

        TransferStep withdraw = saveWithdraw(transfer, bankTranId);
        log.info("대여 송금 접수 transferId={} contractId={}", transfer.getId(), request.contractId());
        return Optional.of(withdraw);
    }

    /**
     * 갚기를 접수하고 보낼 출금 단계를 준다. 은행은 이 트랜잭션이 커밋된 뒤에 부른다(P1).
     * 같은 계약의 접수가 겹치지 않게 회차를 먼저 잠근 뒤 다시 검사한다. 잠그기 전에 다른 것을 읽으면
     * 그때의 시점이 굳어, 잠금을 기다리는 동안 커밋된 앞 요청의 갚기가 안 보인다.
     * P3: 같은 멱등 키가 동시에 와 유일 제약에 걸리면 예외를 그대로 올려 모두 되돌린다.
     */
    @Transactional
    public TransferStep acceptRepayment(TransferRepayRequest request, Instant now) {
        Installment installment = installmentRepository.findByContractIdForUpdate(request.contractId()).stream()
                .filter(row -> row.getId() == request.installmentId()).findFirst().orElseThrow();
        requireRepayable(installment, request.amount(), now);

        String bankTranId = bankTranIdGenerator.next();
        Transfer transfer = transferRepository.save(Transfer.builder()
                .requestNo("R-" + LocalDate.ofInstant(now, KST).format(DateTimeFormatter.BASIC_ISO_DATE)
                        + "-" + bankTranId.substring(bankTranId.length() - 9))
                .idemKey(request.idemKey())
                .contractId(installment.getContractId())
                .contractNo(installment.getContractNo())
                .kind(TransferKind.REPAY)
                .installmentId(installment.getId())
                .senderId(request.sender().userId())
                .receiverId(request.receiver().userId())
                .senderName(request.sender().name())
                .receiverName(request.receiver().name())
                .senderFintechUseNum(request.sender().fintechUseNum())
                .receiverFintechUseNum(request.receiver().fintechUseNum())
                .amount(installment.getAmount())
                .requestedAt(now.truncatedTo(ChronoUnit.MILLIS))
                .build());
        TransferStep withdraw = saveWithdraw(transfer, bankTranId);
        log.info("갚기 접수 transferId={} contractId={} installmentId={}",
                transfer.getId(), transfer.getContractId(), transfer.getInstallmentId());
        return withdraw;
    }

    /** 지금 갚을 수 있는 회차인지 본다. 아니면 이유에 맞는 오류를 던진다. 상환일은 한국 날짜로 본다. */
    public void requireRepayable(Installment installment, long amount, Instant now) {
        if (!InstallmentQueryService.REMAINING.contains(installment.getStatus())) {
            throw new BusinessException(TradeErrorCode.INSTALLMENT_NOT_PAYABLE);
        }
        if (amount != installment.getAmount()) {
            throw new BusinessException(CommonErrorCode.INVALID_STATE,
                    Map.of("status", installment.getStatus().name()));
        }
        if (installment.getDueDate().isAfter(LocalDate.ofInstant(now, KST))) {
            throw new BusinessException(TradeErrorCode.INSTALLMENT_NOT_DUE,
                    Map.of("dueDate", installment.getDueDate().toString()));
        }
        transferRepository.findPendingRepayment(installment.getContractId()).ifPresent(pending -> {
            throw new BusinessException(TradeErrorCode.REPAYMENT_IN_PROGRESS, Map.of("transferId", pending.getId()));
        });
    }

    private TransferStep saveWithdraw(Transfer transfer, String bankTranId) {
        return stepRepository.save(TransferStep.builder()
                .transferId(transfer.getId())
                .type(TransferStepType.WITHDRAW)
                .seq(1)
                .bankTranId(bankTranId)
                .fintechUseNum(transfer.getSenderFintechUseNum())
                .amount(transfer.getAmount())
                .requestedAt(transfer.getRequestedAt())
                .build());
    }

    private void publishFailed(TransferDisburseRequest request, Long transferId, TransferFailureCode failureCode) {
        eventPublisher.publish(TransferResultEvent.TOPIC, String.valueOf(request.contractId()),
                TransferResultEvent.failed(request.requestNo(), transferId, request.contractId(), failureCode));
    }

    /**
     * 일정이 잘못된 이유. 올바르면 null이다. 입금이 끝난 뒤 회차를 저장하다 실패하지 않게 회차 표에 걸릴 값을 여기서 모두 막는다.
     * 지난 날짜인지는 보지 않는다.
     */
    private static String findScheduleError(List<ScheduleItem> schedule, long amount) {
        if (schedule == null || schedule.isEmpty()) {
            return "일정이 없음";
        }
        Set<String> labels = new HashSet<>();
        LocalDate previous = null;
        long sum = 0;
        for (ScheduleItem item : schedule) {
            if (item == null) {
                return "빈 줄";
            }
            String label = item.label();
            if (label == null || label.length() > LABEL_MAX_LENGTH || !LABEL.matcher(label).matches()
                    || !labels.add(label)) {
                return "label";
            }
            LocalDate dueDate = item.dueDate();
            // DATE 칸은 1000 ~ 9999년만 받는다
            if (dueDate == null || dueDate.getYear() < 1000 || dueDate.getYear() > 9999
                    || (previous != null && !dueDate.isAfter(previous))) {
                return "dueDate";
            }
            // 남은 금액과 비교해 합이 long을 넘지 않는다
            if (item.amount() == null || item.amount() < 1 || item.amount() > amount - sum) {
                return "amount";
            }
            previous = dueDate;
            sum += item.amount();
        }
        return sum == amount ? null : "금액 합계";
    }

    /** 멱등 키로 찾은 송금이라 보내는 사람은 이미 같다. 나머지 접수 값을 모두 비교한다. */
    private static boolean isSameContent(Transfer saved, TransferDisburseRequest request, String schedule) {
        return saved.getKind() == TransferKind.DISBURSE
                && saved.getRequestNo().equals(request.requestNo())
                && saved.getContractId() == request.contractId()
                && saved.getContractNo().equals(request.contractNo())
                && saved.getAmount() == request.amount()
                && saved.getSenderFintechUseNum().equals(request.sender().fintechUseNum())
                && saved.getSenderName().equals(request.sender().name())
                && saved.getReceiverId() == request.receiver().userId()
                && saved.getReceiverFintechUseNum().equals(request.receiver().fintechUseNum())
                && saved.getReceiverName().equals(request.receiver().name())
                && saved.getSchedule().equals(schedule);
    }
}
