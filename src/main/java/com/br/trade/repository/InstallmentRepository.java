package com.br.trade.repository;

import com.br.trade.dto.installment.RepaymentCheckEvent;
import com.br.trade.entity.Installment;
import com.br.trade.entity.InstallmentStatus;
import jakarta.persistence.LockModeType;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface InstallmentRepository extends JpaRepository<Installment, Long> {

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
              from Installment i
              join Transfer t on t.contractId = i.contractId
             where t.kind = com.br.trade.entity.TransferKind.DISBURSE
               and t.status = com.br.trade.entity.TransferStatus.SUCCEEDED
               and i.status = com.br.trade.entity.InstallmentStatus.SCHEDULED
               and i.dueDate in :dueDates
            """)
    List<RepaymentCheckEvent> findRepaymentChecks(Collection<LocalDate> dueDates);

    /** 여러 계약의 회차. 계약 안의 순서는 API-TR-03과 같다(상환일 → 버전 → 회차 번호). */
    List<Installment> findByContractIdInAndStatusNotOrderByContractIdAscDueDateAscContractVersionAscInstallmentNoAsc(
            Collection<Long> contractIds, InstallmentStatus excluded);
}
