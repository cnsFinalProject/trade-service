package com.br.trade.repository;

import com.br.trade.dto.installment.RepaymentCheckEvent;
import com.br.trade.dto.installment.SignalTarget;
import com.br.trade.entity.Installment;
import com.br.trade.entity.InstallmentStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface InstallmentRepository extends JpaRepository<Installment, Long> {

    /** 돈을 빌려준 계약에서 상환일이 dueDates 중 하나인 안 갚은 회차. 상환 점검(EVT-10)과 상환일 신호의 대상이 같다. */
    String UNPAID_DUE_ON = """
              from Installment i
              join Transfer t on t.contractId = i.contractId
             where t.kind = com.br.trade.entity.TransferKind.DISBURSE
               and t.status = com.br.trade.entity.TransferStatus.SUCCEEDED
               and i.status = com.br.trade.entity.InstallmentStatus.SCHEDULED
               and i.dueDate in :dueDates
            """;

    List<Installment> findByContractIdAndStatusInOrderByInstallmentNo(
            Long contractId, Collection<InstallmentStatus> statuses);

    /** 계약의 모든 회차(대체된 것 포함). 회차 번호는 버전 안의 순서라 일정을 바꾼 계약은 상환일을 먼저 본다. */
    List<Installment> findByContractIdOrderByDueDateAscContractVersionAscInstallmentNoAsc(Long contractId);

    /** 계약의 회차를 모두 잠그고 읽는다. 같은 계약의 갚기 접수가 겹치지 않게 트랜잭션의 첫 SQL로 부른다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Installment i where i.contractId = :contractId order by i.id")
    List<Installment> findByContractIdForUpdate(long contractId);

    @Query("select i.status from Installment i where i.id = :id")
    Optional<InstallmentStatus> findStatus(long id);

    /**
     * P4: 안 갚은 회차(SCHEDULED · OVERDUE)만 다 갚음으로 바꾸고 바뀐 줄 수를 돌려준다. 이미 갚았거나 대체된 회차는 0줄이고 그대로다.
     * actor는 Auditor.current(), 수정 시각은 DB가 채운다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Installment i
               set i.status = com.br.trade.entity.InstallmentStatus.PAID,
                   i.paidPrincipal = i.principal, i.paidInterest = i.interest, i.updatedBy = :actor
             where i.id = :id
               and i.status in (com.br.trade.entity.InstallmentStatus.SCHEDULED,
                                com.br.trade.entity.InstallmentStatus.OVERDUE)
            """)
    int markPaid(long id, String actor);

    /** 빌린 사람의 안 갚은 회차 중 until까지 갚을 것(밀린 것 포함). 회차에 회원이 없어 대여 송금을 받은 사람으로 찾는다. */
    @Query("""
            select i from Installment i
              join Transfer t on t.contractId = i.contractId
             where t.kind = com.br.trade.entity.TransferKind.DISBURSE
               and t.status = com.br.trade.entity.TransferStatus.SUCCEEDED
               and t.receiverId = :borrowerId
               and i.status in (com.br.trade.entity.InstallmentStatus.SCHEDULED,
                                com.br.trade.entity.InstallmentStatus.OVERDUE)
               and i.dueDate <= :until
             order by i.contractId, i.dueDate, i.installmentNo
            """)
    List<Installment> findUnpaidByBorrower(long borrowerId, LocalDate until);

    /** 갚는 날이 dueDates 중 하나인 안 갚은 회차와 갚을 사람. */
    @Query("""
            select new com.br.trade.dto.installment.RepaymentCheckEvent(
                       t.receiverId, i.contractId, i.id, i.dueDate, i.amount)
            """ + UNPAID_DUE_ON)
    List<RepaymentCheckEvent> findRepaymentChecks(Collection<LocalDate> dueDates);

    /** 상환일 신호를 보낼 회차. 대상은 findRepaymentChecks와 같다. */
    @Query("""
            select new com.br.trade.dto.installment.SignalTarget(
                       i.id, i.contractId, t.senderId, t.receiverId, i.label, i.dueDate, i.amount)
            """ + UNPAID_DUE_ON)
    List<SignalTarget> findDueAlertTargets(Collection<LocalDate> dueDates);

    /** 상환일이 today보다 앞인데 안 갚은 회차. 그 회차의 갚기가 반환 보류면 뺀다. */
    @Query("""
            select i from Installment i
             where i.status = com.br.trade.entity.InstallmentStatus.SCHEDULED
               and i.dueDate < :today
               and not exists (select 1 from Transfer r
                                where r.installmentId = i.id
                                  and r.kind = com.br.trade.entity.TransferKind.REPAY
                                  and r.status = com.br.trade.entity.TransferStatus.RETURN_HELD)
             order by i.id
            """)
    List<Installment> findOverdueCandidates(LocalDate today);

    /** P4: 계약의 안 갚은 회차(SCHEDULED, OVERDUE)를 모두 변경 전 회차로 닫는다. 갚은 회차는 그대로다. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Installment i
               set i.status = com.br.trade.entity.InstallmentStatus.SUPERSEDED, i.updatedBy = :actor
             where i.contractId = :contractId
               and i.status in (com.br.trade.entity.InstallmentStatus.SCHEDULED,
                                com.br.trade.entity.InstallmentStatus.OVERDUE)
            """)
    int supersedeUnpaid(long contractId, String actor);

    /** P4: 갚을 예정(SCHEDULED)인 회차만 연체로 바꾼다. 그 사이 갚은 회차는 0줄이고 그대로다. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Installment i
               set i.status = com.br.trade.entity.InstallmentStatus.OVERDUE, i.updatedBy = :actor
             where i.id = :id
               and i.status = com.br.trade.entity.InstallmentStatus.SCHEDULED
            """)
    int markOverdue(long id, String actor);

    /** 연체 신호를 아직 안 보낸 연체 회차. 그 회차의 갚기가 결과를 모르거나 반환 보류면 뺀다. */
    @Query("""
            select new com.br.trade.dto.installment.SignalTarget(
                       i.id, i.contractId, t.senderId, t.receiverId, i.label, i.dueDate, i.amount)
              from Installment i
              join Transfer t on t.contractId = i.contractId
             where t.kind = com.br.trade.entity.TransferKind.DISBURSE
               and t.status = com.br.trade.entity.TransferStatus.SUCCEEDED
               and i.status = com.br.trade.entity.InstallmentStatus.OVERDUE
               and i.overdueNotifiedAt is null
               and not exists (select 1 from Transfer r
                                where r.installmentId = i.id
                                  and r.kind = com.br.trade.entity.TransferKind.REPAY
                                  and r.status in (com.br.trade.entity.TransferStatus.REQUESTED,
                                                   com.br.trade.entity.TransferStatus.UNKNOWN,
                                                   com.br.trade.entity.TransferStatus.RETURN_HELD))
             order by i.id
            """)
    List<SignalTarget> findOverdueSignalTargets();

    /** P4: 아직 연체이고 신호를 안 보낸 회차만 보낸 시각을 적는다. 1줄일 때만 신호를 저장한다. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Installment i
               set i.overdueNotifiedAt = :now, i.updatedBy = :actor
             where i.id = :id
               and i.status = com.br.trade.entity.InstallmentStatus.OVERDUE
               and i.overdueNotifiedAt is null
            """)
    int markOverdueNotified(long id, Instant now, String actor);

    /** 여러 계약의 회차. 계약 안의 순서는 API-TR-03과 같다(상환일 → 버전 → 회차 번호). */
    List<Installment> findByContractIdInAndStatusNotOrderByContractIdAscDueDateAscContractVersionAscInstallmentNoAsc(
            Collection<Long> contractIds, InstallmentStatus excluded);
}
