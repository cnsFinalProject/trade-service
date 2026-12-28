package com.br.trade.repository;

import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepStatus;
import java.time.Instant;
import java.util.Collection;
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

    /** 준 거래번호 중 바로바로가 보낸 것(송금 단계에 있는 것)만. */
    @Query("select s.bankTranId from TransferStep s where s.bankTranId in :bankTranIds")
    Set<String> findExistingBankTranIds(Collection<String> bankTranIds);
}
