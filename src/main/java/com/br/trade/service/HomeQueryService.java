package com.br.trade.service;

import static com.br.trade.service.InstallmentQueryService.REMAINING;

import com.br.trade.dto.home.CalendarResponse;
import com.br.trade.dto.home.CalendarResponse.Direction;
import com.br.trade.dto.home.SummaryResponse;
import com.br.trade.dto.home.SummaryResponse.Role;
import com.br.trade.entity.Installment;
import com.br.trade.entity.InstallmentStatus;
import com.br.trade.entity.Transfer;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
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

    /**
     * API-TR-02. 밀린 회차(그 달 1일보다 먼저 상환일이 지난 OVERDUE)는 그 달 같은 계약의 안 갚은 첫 항목에 붙인다.
     * 붙일 항목이 없으면 이번 달일 때만 오늘 날짜의 항목으로 주고, 어느 쪽이든 합계에는 넣지 않는다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CalendarResponse getCalendar(long userId, YearMonth month) {
        LocalDate today = LocalDate.ofInstant(clock.instant(), KST);
        List<Transfer> disbursements = transferRepository.findSucceededDisbursements(userId);
        Map<Long, List<Installment>> installments = findInstallments(disbursements);
        long receiveTotal = 0;
        long repayTotal = 0;
        Map<LocalDate, List<CalendarResponse.Item>> days = new TreeMap<>();
        for (Transfer disbursement : disbursements) {
            List<Installment> rows = installments.getOrDefault(disbursement.getContractId(), List.of());
            List<Installment> due = rows.stream().filter(row -> YearMonth.from(row.getDueDate()).equals(month)).toList();
            List<Installment> late = rows.stream().filter(row -> row.getStatus() == InstallmentStatus.OVERDUE
                    && row.getDueDate().isBefore(month.atDay(1))).toList();
            Optional<Installment> carrier = firstUnpaid(due);
            if (carrier.isEmpty() && YearMonth.from(today).equals(month)) {
                // 상환일이 더 이르므로 같은 계약의 오늘 회차보다 먼저 넣는다
                late.forEach(row -> add(days, today, toItem(disbursement, userId, row, List.of())));
            }
            for (Installment row : due) {
                add(days, row.getDueDate(), toItem(disbursement, userId, row,
                        carrier.filter(first -> first == row).isPresent() ? late : List.of()));
            }
            long total = due.stream().mapToLong(Installment::getAmount).sum();
            if (isLender(disbursement, userId)) {
                receiveTotal += total;
            } else {
                repayTotal += total;
            }
        }
        return new CalendarResponse(receiveTotal, repayTotal, days.entrySet().stream()
                .map(day -> new CalendarResponse.Day(day.getKey(), day.getValue())).toList());
    }

    private static void add(Map<LocalDate, List<CalendarResponse.Item>> days, LocalDate date,
                            CalendarResponse.Item item) {
        days.computeIfAbsent(date, key -> new ArrayList<>()).add(item);
    }

    /** 상대 이름은 대여 송금에 저장된 것을 쓴다. */
    private static CalendarResponse.Item toItem(Transfer disbursement, long userId, Installment row,
                                                List<Installment> overdue) {
        boolean lender = isLender(disbursement, userId);
        return new CalendarResponse.Item(row.getContractId(), row.getId(), row.getLabel(),
                lender ? Direction.RECEIVE : Direction.REPAY, row.getAmount(), row.getStatus(),
                lender ? disbursement.getReceiverName() : disbursement.getSenderName(),
                overdue.stream().map(late -> new CalendarResponse.Overdue(
                        late.getId(), late.getLabel(), late.getDueDate(), late.getAmount())).toList());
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
