package com.br.trade.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.client.UserClient;
import com.br.trade.dto.installment.InstallmentRepayRequest;
import com.br.trade.dto.installment.RepaymentResponse;
import com.br.trade.dto.transfer.TransferDisburseRequest.Party;
import com.br.trade.dto.transfer.TransferPrecheckResponse;
import com.br.trade.dto.transfer.TransferRepayRequest;
import com.br.trade.dto.transfer.TransferStatusResponse.Status;
import com.br.trade.dto.user.PinApprovalConsumeRequest;
import com.br.trade.dto.user.PinApprovalConsumeResponse;
import com.br.trade.dto.user.TransferAccountResponse;
import com.br.trade.entity.Installment;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStep;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * API-TR-04 상환 요청. 검사하고 접수까지만 하고, 이체는 답한 뒤에 한다.
 * user · 은행 호출이 DB 트랜잭션 안에 들어가지 않게 @Transactional을 걸지 않는다(P1). 저장은 TransferService가 한다.
 * 승인 토큰 · 이름 · 핀테크이용번호는 로그에 남기지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RepaymentService {

    /** tb_rmt_t의 이름 칸 길이 */
    private static final int NAME_MAX_LENGTH = 50;

    private final InstallmentRepository installmentRepository;
    private final TransferRepository transferRepository;
    private final PrimaryAccountService primaryAccountService;
    private final TransferPrecheckService transferPrecheckService;
    private final UserClient userClient;
    private final TransferService transferService;
    private final TransferSendService transferSendService;
    /** 스프링 부트의 기본 실행기. TaskExecutor 빈이 여럿이라 이름으로 고른다. */
    private final TaskExecutor applicationTaskExecutor;

    /**
     * P3: 같은 멱등 키로 이미 접수했으면 그 송금의 지금 상태로 답한다. 거절은 저장하지 않아 같은 키로 다시 오면 새로 검사한다.
     * 검사하는 사이 같은 키의 첫 요청이 접수됐을 수 있어, 어떤 이유로 실패하든 답하기 직전에 한 번 더 찾는다.
     */
    public RepaymentResponse repay(long userId, long installmentId, String idemKey, InstallmentRepayRequest request) {
        Optional<RepaymentResponse> first = findFirstResult(userId, installmentId, idemKey, request.amount());
        if (first.isPresent()) {
            return first.get();
        }
        TransferStep withdraw;
        try {
            withdraw = accept(userId, installmentId, idemKey, request);
        } catch (RuntimeException e) {
            RepaymentResponse saved =
                    findFirstResult(userId, installmentId, idemKey, request.amount()).orElseThrow(() -> e);
            log.info("같은 멱등 키의 첫 요청이 먼저 접수돼 그 결과로 답함 transferId={} {}",
                    saved.transferId(), e.getClass().getSimpleName());
            return saved;
        }
        send(withdraw, userId);
        return new RepaymentResponse(withdraw.getTransferId(), Status.REQUESTED);
    }

    /** 이 회원이 같은 멱등 키로 접수한 송금. 회차나 금액이 다르거나 대여 송금이면 422다. 승인 토큰은 비교하지 않는다. */
    private Optional<RepaymentResponse> findFirstResult(long userId, long installmentId, String idemKey, long amount) {
        return transferRepository.findBySenderIdAndIdemKey(userId, idemKey).map(saved -> {
            if (saved.getKind() != TransferKind.REPAY || saved.getInstallmentId() != installmentId
                    || saved.getAmount() != amount) {
                throw new BusinessException(CommonErrorCode.IDEMPOTENCY_KEY_REUSED);
            }
            return new RepaymentResponse(saved.getId(), Status.of(saved.getStatus()));
        });
    }

    /** 명세의 처리 순서대로 검사한다. 승인 토큰은 한 번만 쓸 수 있어 다른 검사를 모두 지난 뒤 저장 바로 앞에서 쓴다. */
    private TransferStep accept(long userId, long installmentId, String idemKey, InstallmentRepayRequest request) {
        // 없는 회차인지 남의 회차인지 알려 주지 않는다
        Installment installment = installmentRepository.findById(installmentId)
                .orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_PARTY));
        long contractId = installment.getContractId();
        Transfer disbursement = transferRepository.findActiveDisbursement(contractId).orElseThrow(
                () -> new IllegalStateException("대여 송금 없이 회차가 있는 계약 contractId=" + contractId));
        long lenderId = disbursement.getSenderId();
        if (lenderId == userId) {
            throw new BusinessException(TradeErrorCode.ROLE_NOT_ALLOWED);
        }
        if (disbursement.getReceiverId() != userId) {
            throw new BusinessException(CommonErrorCode.NOT_PARTY);
        }
        transferService.requireRepayable(installment, request.amount(), Instant.now());

        TransferAccountResponse borrower = getAccount(userId, installmentId);
        TransferAccountResponse lender = getAccount(lenderId, installmentId);
        if (borrower.fintechUseNum().equals(lender.fintechUseNum())) {
            throw new BusinessException(TradeErrorCode.SAME_ACCOUNT);
        }
        TransferPrecheckResponse precheck =
                transferPrecheckService.precheck(userId, installment.getAmount(), () -> borrower, lender.bankCode());
        if (!precheck.ok()) {
            throw new BusinessException(switch (precheck.reason()) {
                case INSUFFICIENT_BALANCE -> TradeErrorCode.INSUFFICIENT_BALANCE;
                case DAILY_LIMIT_EXCEEDED -> TradeErrorCode.DAILY_LIMIT_EXCEEDED;
                case BANK_MAINTENANCE -> TradeErrorCode.BANK_MAINTENANCE;
            });
        }
        consumeApproval(new PinApprovalConsumeRequest(request.approvalToken(), userId,
                PinApprovalConsumeRequest.Purpose.REPAY, installmentId, idemKey));
        return transferService.acceptRepayment(
                new TransferRepayRequest(idemKey, contractId, installmentId, request.amount(),
                        toParty(userId, borrower), toParty(lenderId, lender)),
                Instant.now());
    }

    private TransferAccountResponse getAccount(long userId, long installmentId) {
        Consumer<String> logFailure = reason -> log.warn(
                "주계좌를 받지 못해 갚기를 접수하지 않음 installmentId={} userId={} {}", installmentId, userId, reason);
        TransferAccountResponse account = primaryAccountService.get(userId, logFailure);
        String name = account.holderName();
        if (!StringUtils.hasText(name) || name.length() > NAME_MAX_LENGTH) {
            logFailure.accept("예금주가 비었거나 50자를 넘음");
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        return account;
    }

    private static Party toParty(long userId, TransferAccountResponse account) {
        return new Party(userId, account.fintechUseNum(), account.holderName());
    }

    /** 답을 못 받으면 토큰이 쓰였는지 모른다. operationId가 멱등 키라 같은 키 · 같은 토큰으로 다시 오면 user가 첫 결과를 준다. */
    private void consumeApproval(PinApprovalConsumeRequest request) {
        PinApprovalConsumeResponse response = null;
        String failure = "빈 응답";
        try {
            response = userClient.consumePinApproval(request);
        } catch (BusinessException e) {
            failure = e.getErrorCode().name();
        } catch (RuntimeException e) {
            // 예외 문장에 응답 내용이 들어갈 수 있어 종류만 남긴다
            failure = e.getClass().getSimpleName();
        }
        if (response == null || response.valid() == null) {
            log.warn("PIN 승인을 확인하지 못해 갚기를 접수하지 않음 installmentId={} userId={} {}",
                    request.targetId(), request.userId(), failure);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (!response.valid()) {
            log.info("PIN 승인이 맞지 않아 갚기를 접수하지 않음 installmentId={} userId={} reason={}",
                    request.targetId(), request.userId(), response.reason());
            throw new BusinessException(TradeErrorCode.PIN_APPROVAL_INVALID);
        }
    }

    private void send(TransferStep withdraw, long borrowerId) {
        try {
            applicationTaskExecutor.execute(() -> transferSendService.sendNew(withdraw, borrowerId));
        } catch (RuntimeException e) {
            // 이미 커밋돼 접수된 것이라 실패로 답하지 않는다. 남은 단계는 1분 작업(TransferRecoveryScheduler)이 이어 간다
            log.error("갚기를 접수했지만 은행에 보내는 일을 맡기지 못함 transferId={} stepId={} {}",
                    withdraw.getTransferId(), withdraw.getId(), e.getClass().getSimpleName());
        }
    }
}
