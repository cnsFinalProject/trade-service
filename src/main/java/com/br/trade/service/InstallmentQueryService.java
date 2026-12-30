package com.br.trade.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.client.ContractClient;
import com.br.trade.dto.contract.ContractPartyResponse;
import com.br.trade.dto.installment.InstallmentListResponse;
import com.br.trade.dto.installment.RemainingInstallmentListResponse;
import com.br.trade.dto.installment.RemainingInstallmentListResponse.Item;
import com.br.trade.dto.installment.RemainingInstallmentListResponse.PendingRepayment;
import com.br.trade.dto.transfer.TransferStatusResponse;
import com.br.trade.entity.Installment;
import com.br.trade.entity.InstallmentStatus;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStep;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferStepRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 상환 회차 조회. API-TR-03은 회원에게, INT-TR-02는 다른 서비스에 준다. */
@Slf4j
@Service
public class InstallmentQueryService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** 안 갚은 회차의 상태 */
    static final List<InstallmentStatus> REMAINING = List.of(InstallmentStatus.SCHEDULED, InstallmentStatus.OVERDUE);

    private final InstallmentRepository installmentRepository;
    private final TransferRepository transferRepository;
    private final TransferStepRepository stepRepository;
    private final ContractClient contractClient;
    private final Clock clock;
    /** getRemaining과 같은 설정. contract 호출을 트랜잭션 밖에 두려고 DB를 읽는 부분만 감싼다. */
    private final TransactionTemplate snapshot;

    @Autowired
    public InstallmentQueryService(InstallmentRepository installmentRepository, TransferRepository transferRepository,
                                   TransferStepRepository stepRepository, ContractClient contractClient,
                                   PlatformTransactionManager transactionManager) {
        this(installmentRepository, transferRepository, stepRepository, contractClient, transactionManager,
                Clock.systemUTC());
    }

    InstallmentQueryService(InstallmentRepository installmentRepository, TransferRepository transferRepository,
                            TransferStepRepository stepRepository, ContractClient contractClient,
                            PlatformTransactionManager transactionManager, Clock clock) {
        this.installmentRepository = installmentRepository;
        this.transferRepository = transferRepository;
        this.stepRepository = stepRepository;
        this.contractClient = contractClient;
        this.clock = clock;
        this.snapshot = new TransactionTemplate(transactionManager);
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    /**
     * API-TR-03. 당사자인지는 실패하지 않은 대여 송금의 두 사람으로 보고, 그런 송금이 없을 때만 contract에 묻는다.
     * 대여 송금이 끝나기 전이면 빈 응답이다. contract만 끝났다고 하면 갚을 돈이 없는 것처럼 보이지 않게 500으로 답한다.
     */
    public InstallmentListResponse getInstallments(long contractId, long userId, boolean includeSuperseded) {
        Optional<InstallmentListResponse> found = snapshot.execute(tx ->
                transferRepository.findActiveDisbursement(contractId)
                        .map(disbursement -> toResponse(disbursement, userId, includeSuperseded)));
        return found.orElseGet(() -> askContract(contractId, userId));
    }

    private InstallmentListResponse askContract(long contractId, long userId) {
        ContractPartyResponse party = contractClient.getParty(contractId, userId);
        if (!party.isParty()) {
            throw new BusinessException(CommonErrorCode.NOT_PARTY);
        }
        if (party.disbursed()) {
            log.warn("contract는 대여 송금이 끝났다는데 trade에 기록이 없음 contractId={}", contractId);
            throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
        }
        return InstallmentListResponse.EMPTY;
    }

    private InstallmentListResponse toResponse(Transfer disbursement, long userId, boolean includeSuperseded) {
        boolean borrower = disbursement.getReceiverId() == userId;
        if (!borrower && disbursement.getSenderId() != userId) {
            throw new BusinessException(CommonErrorCode.NOT_PARTY);
        }
        if (disbursement.getStatus() != TransferStatus.SUCCEEDED) {
            return InstallmentListResponse.EMPTY;
        }
        long contractId = disbursement.getContractId();
        List<Installment> installments = installmentRepository
                .findByContractIdOrderByDueDateAscContractVersionAscInstallmentNoAsc(contractId);
        Optional<Transfer> pending = transferRepository.findPendingRepayment(contractId);
        Map<Long, Instant> paidAt = new HashMap<>();
        transferRepository.findByContractIdAndKindAndStatus(contractId, TransferKind.REPAY, TransferStatus.SUCCEEDED)
                .forEach(repaid -> paidAt.put(repaid.getInstallmentId(), repaid.getCompletedAt()));
        LocalDate today = LocalDate.ofInstant(clock.instant(), KST);
        return new InstallmentListResponse(
                disbursement.getAmount(),
                sum(installments, List.of(InstallmentStatus.PAID)),
                sum(installments, REMAINING),
                installments.stream()
                        .filter(row -> includeSuperseded || row.getStatus() != InstallmentStatus.SUPERSEDED)
                        .map(row -> toItem(row, paidAt.get(row.getId()), today, borrower && pending.isEmpty()))
                        .toList(),
                pending.map(this::toStatus).orElse(null),
                disbursement.getCompletedAt());
    }

    private static InstallmentListResponse.Item toItem(Installment row, Instant paidAt, LocalDate today,
                                                       boolean canRepay) {
        return new InstallmentListResponse.Item(row.getId(), row.getLabel(), row.getDueDate(), row.getAmount(),
                row.getStatus(),
                overdueDays(row, today),
                paidAt,
                canRepay && REMAINING.contains(row.getStatus()) && !row.getDueDate().isAfter(today));
    }

    private TransferStatusResponse toStatus(Transfer repayment) {
        return TransferStatusResponse.pending(repayment, stepRepository.findSucceededWithdrawal(repayment.getId())
                .map(TransferStep::getCompletedAt).orElse(null));
    }

    static long overdueDays(Installment row, LocalDate today) {
        return row.getStatus() == InstallmentStatus.OVERDUE ? ChronoUnit.DAYS.between(row.getDueDate(), today) : 0;
    }

    static long sum(List<Installment> installments, Collection<InstallmentStatus> statuses) {
        return installments.stream().filter(row -> statuses.contains(row.getStatus()))
                .mapToLong(Installment::getAmount).sum();
    }

    /**
     * INT-TR-02 / F-CTR-26 · F-CTR-27 · F-AI-04 남은 회차와 결과를 모르는 갚기.
     * 회차와 갚기를 한 트랜잭션에서 읽어 같은 때의 값을 준다. 따로 읽으면 그 사이 끝난 갚기가 둘 다에서 빠지거나 겹친다.
     * DB 기본 설정이 달라도 두 조회가 같은 시점을 보게 격리 수준을 적는다. 회차가 없는 계약은 200에 빈 목록이다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RemainingInstallmentListResponse getRemaining(long contractId) {
        List<Installment> installments =
                installmentRepository.findByContractIdAndStatusInOrderByInstallmentNo(contractId, REMAINING);
        PendingRepayment pending = transferRepository.findPendingRepayment(contractId)
                .map(InstallmentQueryService::toPending)
                .orElse(null);
        return new RemainingInstallmentListResponse(
                installments.stream().mapToLong(Installment::getAmount).sum(),
                installments.stream().map(InstallmentQueryService::toItem).toList(),
                pending);
    }

    private static Item toItem(Installment installment) {
        return new Item(installment.getId(), installment.getLabel(), installment.getDueDate(),
                installment.getAmount(), installment.getStatus());
    }

    private static PendingRepayment toPending(Transfer transfer) {
        return new PendingRepayment(transfer.getInstallmentId(), transfer.getAmount(),
                transfer.getStatus() == TransferStatus.REQUESTED
                        ? PendingRepayment.Status.REQUESTED : PendingRepayment.Status.CONFIRMING);
    }
}
