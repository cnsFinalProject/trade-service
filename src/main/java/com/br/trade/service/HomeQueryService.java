package com.br.trade.service;

import static com.br.trade.service.InstallmentQueryService.REMAINING;

import com.br.trade.dto.home.SummaryResponse;
import com.br.trade.dto.home.SummaryResponse.Role;
import com.br.trade.entity.Installment;
import com.br.trade.entity.InstallmentStatus;
import com.br.trade.entity.Transfer;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 홈의 금액 요약과 상환 일정. 회원이 당사자인 성공한 대여 송금으로 약속을 찾고 trade DB만 읽는다.
 * 송금과 회차를 같은 시점으로 읽는 이유는 {@link InstallmentQueryService#getRemaining}과 같다.
 */
@Service
public class HomeQueryService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final TransferRepository transferRepository;
    private final InstallmentRepository installmentRepository;
    private final Clock clock;

    @Autowired
    public HomeQueryService(TransferRepository transferRepository, InstallmentRepository installmentRepository) {
        this(transferRepository, installmentRepository, Clock.systemUTC());
    }

    HomeQueryService(TransferRepository transferRepository, InstallmentRepository installmentRepository, Clock clock) {
        this.transferRepository = transferRepository;
        this.installmentRepository = installmentRepository;
        this.clock = clock;
    }

    /** API-TR-01. 안 갚은 회차가 없는(완납) 계약은 includeCompleted일 때만 준다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SummaryResponse getSummary(long userId, boolean includeCompleted) {
        LocalDate today = LocalDate.ofInstant(clock.instant(), KST);
        List<Transfer> disbursements = transferRepository.findSucceededDisbursements(userId);
        Map<Long, List<Installment>> installments = findInstallments(disbursements);
        List<SummaryResponse.Contract> contracts = disbursements.stream()
                .map(disbursement -> toContract(disbursement, userId,
                        installments.getOrDefault(disbursement.getContractId(), List.of()), today))
                .filter(contract -> includeCompleted || contract.nextDueDate() != null)
                .toList();
        return new SummaryResponse(sumRemaining(contracts, Role.LENDER), sumRemaining(contracts, Role.BORROWER),
                contracts);
    }

    /** 계약마다 대체되지 않은 회차를 API-TR-03의 순서로 준다. */
    private Map<Long, List<Installment>> findInstallments(List<Transfer> disbursements) {
        if (disbursements.isEmpty()) {
            return Map.of();
        }
        return installmentRepository
                .findByContractIdInAndStatusNotOrderByContractIdAscDueDateAscContractVersionAscInstallmentNoAsc(
                        disbursements.stream().map(Transfer::getContractId).toList(), InstallmentStatus.SUPERSEDED)
                .stream().collect(Collectors.groupingBy(Installment::getContractId));
    }

    private static SummaryResponse.Contract toContract(Transfer disbursement, long userId, List<Installment> rows,
                                                       LocalDate today) {
        Optional<Installment> next = firstUnpaid(rows);
        return new SummaryResponse.Contract(
                disbursement.getContractId(),
                isLender(disbursement, userId) ? Role.LENDER : Role.BORROWER,
                InstallmentQueryService.sum(rows, REMAINING),
                next.map(Installment::getDueDate).orElse(null),
                next.map(Installment::getAmount).orElse(null),
                rows.stream().anyMatch(row -> row.getStatus() == InstallmentStatus.OVERDUE),
                rows.stream().mapToLong(row -> InstallmentQueryService.overdueDays(row, today)).max().orElse(0),
                rows.stream().map(row -> new SummaryResponse.Item(row.getId(), row.getLabel(), row.getDueDate(),
                        row.getAmount(), row.getStatus())).toList());
    }

    private static long sumRemaining(List<SummaryResponse.Contract> contracts, Role role) {
        return contracts.stream().filter(contract -> contract.myRole() == role)
                .mapToLong(SummaryResponse.Contract::remaining).sum();
    }

    private static Optional<Installment> firstUnpaid(List<Installment> rows) {
        return rows.stream().filter(row -> REMAINING.contains(row.getStatus())).findFirst();
    }

    private static boolean isLender(Transfer disbursement, long userId) {
        return disbursement.getSenderId() == userId;
    }
}
