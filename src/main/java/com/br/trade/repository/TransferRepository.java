package com.br.trade.repository;

import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface TransferRepository extends JpaRepository<Transfer, Long> {

    Optional<Transfer> findBySenderIdAndIdemKey(Long senderId, String idemKey);

    /** 계약의 실패하지 않은 대여 송금. 유일 제약(actvtn_dtbn_key)이 있어 많아야 1건이다. */
    @Query("""
            select t from Transfer t
             where t.contractId = :contractId
               and t.kind = com.br.trade.entity.TransferKind.DISBURSE
               and t.status <> com.br.trade.entity.TransferStatus.FAILED
            """)
    Optional<Transfer> findActiveDisbursement(long contractId);

    /** 계약의 결과가 정해지지 않은 갚기. 유일 제약(actvtn_rpmt_key)이 있어 많아야 1건이다. */
    @Query("""
            select t from Transfer t
             where t.contractId = :contractId
               and t.kind = com.br.trade.entity.TransferKind.REPAY
               and t.status in (com.br.trade.entity.TransferStatus.REQUESTED,
                                com.br.trade.entity.TransferStatus.UNKNOWN,
                                com.br.trade.entity.TransferStatus.RETURN_HELD)
            """)
    Optional<Transfer> findPendingRepayment(long contractId);

    /** 송금 줄을 잠그고 읽는다. 같은 송금의 결과 저장이 겹치지 않게 단계보다 먼저 잠근다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Transfer t where t.id = :id")
    Optional<Transfer> findByIdForUpdate(long id);

    @Query("select t.status from Transfer t where t.id = :id")
    Optional<TransferStatus> findStatus(long id);

    /**
     * P4: 지금 상태가 from에 있을 때만 바꾸고 바뀐 줄 수를 돌려준다. 확정된 송금(SUCCEEDED · FAILED)은 from에 있어도 0줄이고 그대로다.
     * actor는 Auditor.current(), 수정 시각은 DB가 채운다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Transfer t
               set t.status = :to, t.updatedBy = :actor
             where t.id = :id
               and t.status in :from
               and t.status not in (com.br.trade.entity.TransferStatus.SUCCEEDED,
                                    com.br.trade.entity.TransferStatus.FAILED)
            """)
    int changeStatus(long id, Collection<TransferStatus> from, TransferStatus to, String actor);

    /**
     * P4: 진행 중(REQUESTED · UNKNOWN)인 송금을 SUCCEEDED나 FAILED로 끝내고 바뀐 줄 수를 돌려준다. 그 밖의 상태는 0줄이고 그대로다.
     * failureCode는 실패일 때만, completedAt은 성공일 때만 넣는다. actor는 Auditor.current(), 수정 시각은 DB가 채운다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Transfer t
               set t.status = :to, t.failureCode = :failureCode, t.completedAt = :completedAt, t.updatedBy = :actor
             where t.id = :id
               and t.status in (com.br.trade.entity.TransferStatus.REQUESTED,
                                com.br.trade.entity.TransferStatus.UNKNOWN)
            """)
    int settle(long id, TransferStatus to, TransferFailureCode failureCode, Instant completedAt, String actor);

    /** 반환 보류인 송금 중 마지막 반환이 from이거나 그 뒤에 거절된 것. 오래 멈춘 것부터 준다. */
    @Query("""
            select t.id as transferId, t.requestNo as requestNo, t.kind as kind, s.updatedAt as since
              from Transfer t join TransferStep s on s.transferId = t.id
             where t.status = com.br.trade.entity.TransferStatus.RETURN_HELD
               and s.type = com.br.trade.entity.TransferStepType.RETURN
               and s.seq = (select max(r.seq) from TransferStep r
                             where r.transferId = t.id and r.type = com.br.trade.entity.TransferStepType.RETURN)
               and s.updatedAt >= :from
             order by s.updatedAt, t.id
            """)
    List<HeldReturn> findHeldReturns(Instant from);

    interface HeldReturn {

        long getTransferId();

        String getRequestNo();

        TransferKind getKind();

        /** 마지막 반환이 거절로 저장된 시각(단계의 수정 시각) */
        Instant getSince();
    }
}
