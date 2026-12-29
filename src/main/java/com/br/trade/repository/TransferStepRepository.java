package com.br.trade.repository;

import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepStatus;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface TransferStepRepository extends JpaRepository<TransferStep, Long> {

    /** 회원이 보낸 송금(대여 · 갚기)의 출금 중 from부터 요청한 것의 합. 결과를 모르는 것도 세고 거절된 것만 뺀다. */
    @Query("""
            select coalesce(sum(s.amount), 0) from TransferStep s
              join Transfer t on t.id = s.transferId
             where t.senderId = :senderId
               and s.type = com.br.trade.entity.TransferStepType.WITHDRAW
               and s.status <> com.br.trade.entity.TransferStepStatus.REJECTED
               and s.requestedAt >= :from
            """)
    long sumWithdrawalsSince(long senderId, Instant from);

    /**
     * P4: 아직 확정되지 않은 단계(REQUESTED · UNKNOWN)만 바꾸고 바뀐 줄 수를 돌려준다. 확정된 단계는 0줄이고 그대로다.
     * to가 UNKNOWN이면 결과 모름으로 두고 조회로 확정한다(P2). REQUESTED로는 되돌리지 않는다(0줄).
     * completedAt은 SUCCEEDED일 때만 넣는다. actor는 Auditor.current(), 수정 시각은 DB가 채운다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update TransferStep s
               set s.status = :to, s.completedAt = :completedAt, s.updatedBy = :actor
             where s.id = :id
               and s.status in (com.br.trade.entity.TransferStepStatus.REQUESTED,
                                com.br.trade.entity.TransferStepStatus.UNKNOWN)
               and :to <> com.br.trade.entity.TransferStepStatus.REQUESTED
            """)
    int finish(long id, TransferStepStatus to, Instant completedAt, String actor);

    /** 송금의 마지막 반환 차례. 반환이 없으면 0이다. */
    @Query("""
            select coalesce(max(s.seq), 0) from TransferStep s
             where s.transferId = :transferId
               and s.type = com.br.trade.entity.TransferStepType.RETURN
            """)
    int findLastReturnSeq(long transferId);

    /** 결과를 조회할 단계: 진행 중인 송금에서 before보다 먼저 요청했는데 아직 확정되지 않은 것. 오래된 것부터 준다. */
    @Query("""
            select s from TransferStep s
              join Transfer t on t.id = s.transferId
             where s.status in (com.br.trade.entity.TransferStepStatus.REQUESTED,
                                com.br.trade.entity.TransferStepStatus.UNKNOWN)
               and t.status in (com.br.trade.entity.TransferStatus.REQUESTED,
                                com.br.trade.entity.TransferStatus.UNKNOWN)
               and s.requestedAt < :before
             order by s.requestedAt, s.id
            """)
    List<TransferStep> findUnconfirmed(Instant before);

    /**
     * 다시 보낼 단계: 송금이 REQUESTED인데 마지막 단계가 거절된 입금 · 반환인 것. 오래된 것부터 준다.
     * 확정 거절된 입금은 뒤에 반환 단계가 있고 확정 거절된 반환은 송금이 RETURN_HELD라, 점검이거나 은행에 안 들어간 것만 남는다.
     */
    @Query("""
            select s from TransferStep s
              join Transfer t on t.id = s.transferId
             where t.status = com.br.trade.entity.TransferStatus.REQUESTED
               and s.status = com.br.trade.entity.TransferStepStatus.REJECTED
               and s.type in (com.br.trade.entity.TransferStepType.DEPOSIT,
                              com.br.trade.entity.TransferStepType.RETURN)
               and s.id = (select max(l.id) from TransferStep l where l.transferId = t.id)
             order by s.requestedAt, s.id
            """)
    List<TransferStep> findResendable();

    /** 송금의 성공한 출금. 출금은 다시 보내지 않아 많아야 1건이다. */
    @Query("""
            select s from TransferStep s
             where s.transferId = :transferId
               and s.type = com.br.trade.entity.TransferStepType.WITHDRAW
               and s.status = com.br.trade.entity.TransferStepStatus.SUCCEEDED
            """)
    Optional<TransferStep> findSucceededWithdrawal(long transferId);

    List<TransferStep> findByTransferIdInAndStatus(Collection<Long> transferIds, TransferStepStatus status);

    /** 송금의 마지막 단계. */
    Optional<TransferStep> findFirstByTransferIdOrderByIdDesc(long transferId);

    /** P4: 아직 알리지 않은 단계에만 알린 시각을 넣고 바뀐 줄 수를 돌려준다. actor는 Auditor.current(), 수정 시각은 DB가 채운다. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update TransferStep s
               set s.alertedAt = :alertedAt, s.updatedBy = :actor
             where s.id = :id
               and s.alertedAt is null
            """)
    int markAlerted(long id, Instant alertedAt, String actor);

    /** 준 거래번호 중 바로바로가 보낸 것(송금 단계에 있는 것)만. */
    @Query("select s.bankTranId from TransferStep s where s.bankTranId in :bankTranIds")
    Set<String> findExistingBankTranIds(Collection<String> bankTranIds);
}
