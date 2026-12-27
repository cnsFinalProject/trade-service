package com.br.trade.service;

import com.br.trade.dto.transfer.TransferDisburseRequest;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepType;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferStepRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 송금 접수. 이름 · 핀테크이용번호는 로그에 남기지 않는다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class TransferService {

    private final TransferRepository transferRepository;
    private final TransferStepRepository stepRepository;
    private final BankTranIdGenerator bankTranIdGenerator;

    /**
     * 대여 송금을 접수한다. 새로 만들었으면 보낼 출금 단계를, 이미 있던 요청이면 빈 값을 준다.
     * 빈 값이면 부르는 쪽은 은행을 부르지 않는다.
     * P1: 은행을 부르기 전에 송금과 출금 단계를 함께 저장한다. 은행은 이 트랜잭션이 커밋된 뒤에 부른다.
     * P3: 같은 요청은 한 번만 만든다. 동시에 와서 유일 제약에 걸리면 예외를 그대로 올려 모두 되돌린다.
     * 같은 트랜잭션에서는 먼저 저장된 줄이 안 보일 수 있어 다시 읽지 않는다. 다시 부르면 앞의 두 검사에서 걸러진다.
     */
    @Transactional
    public Optional<TransferStep> acceptDisbursement(TransferDisburseRequest request) {
        Optional<Transfer> sameKey =
                transferRepository.findBySenderIdAndIdemKey(request.sender().userId(), request.idemKey());
        if (sameKey.isPresent()) {
            if (!isSameContent(sameKey.get(), request)) {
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
                .schedule(request.schedule())
                .requestedAt(requestedAt)
                .build());
        TransferStep withdraw = stepRepository.save(TransferStep.builder()
                .transferId(transfer.getId())
                .type(TransferStepType.WITHDRAW)
                .seq(1)
                .bankTranId(bankTranId)
                .fintechUseNum(request.sender().fintechUseNum())
                .amount(request.amount())
                .requestedAt(requestedAt)
                .build());
        log.info("대여 송금 접수 transferId={} contractId={}", transfer.getId(), request.contractId());
        return Optional.of(withdraw);
    }

    /** 멱등 키로 찾은 송금이라 보내는 사람은 이미 같다. 나머지 접수 값을 모두 비교한다. */
    private static boolean isSameContent(Transfer saved, TransferDisburseRequest request) {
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
                && saved.getSchedule().equals(request.schedule());
    }
}
