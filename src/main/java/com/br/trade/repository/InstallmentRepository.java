package com.br.trade.repository;

import com.br.trade.dto.installment.RepaymentCheckEvent;
import com.br.trade.entity.Installment;
import com.br.trade.entity.InstallmentStatus;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface InstallmentRepository extends JpaRepository<Installment, Long> {

    List<Installment> findByContractIdAndStatusInOrderByInstallmentNo(
            Long contractId, Collection<InstallmentStatus> statuses);

    /** 계약의 모든 회차(대체된 것 포함). 회차 번호는 버전 안의 순서라 일정을 바꾼 계약은 상환일을 먼저 본다. */
    List<Installment> findByContractIdOrderByDueDateAscContractVersionAscInstallmentNoAsc(Long contractId);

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
}
