package com.br.trade.repository;

import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStepType;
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

    Optional<Transfer> findByRequestNo(String requestNo);

    /** 계약의 송금 기록 전부. 종류와 상태를 가리지 않고 요청한 순서로 준다. */
    List<Transfer> findByContractIdOrderByRequestedAtAscIdAsc(Long contractId);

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

    List<Transfer> findByContractIdAndKindAndStatus(Long contractId, TransferKind kind, TransferStatus status);

    boolean existsByInstallmentIdAndKindAndStatusIn(
            Long installmentId, TransferKind kind, Collection<TransferStatus> statuses);

    /** 회원이 보냈거나 받은 성공한 대여 송금. 유일 제약(actvtn_dtbn_key)이 있어 계약마다 많아야 1건이다. */
    @Query("""
            select t from Transfer t
             where t.kind = com.br.trade.entity.TransferKind.DISBURSE
               and t.status = com.br.trade.entity.TransferStatus.SUCCEEDED
               and (t.senderId = :userId or t.receiverId = :userId)
             order by t.contractId
            """)
    List<Transfer> findSucceededDisbursements(long userId);

    /** 계약의 대여 송금과 갚기 중 상태가 같은 것. 끝난 순서로 준다. */
    List<Transfer> findByContractIdAndStatusOrderByCompletedAtAscIdAsc(Long contractId, TransferStatus status);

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

    /**
     * 진행 중인 송금 중 from이거나 그 뒤, before보다 먼저 멈추기 시작한 것. 오래 멈춘 것부터 준다. 알람과 INT-TR-06이 함께 쓴다.
     * 멈추기 시작한 때(f)는 지금 단계(l)와 같은 종류를 처음 보낸 때다. 다시 보내 새 단계가 생겨도 새로 세지 않는다.
     * 운영자가 다시 누른 재반환(등록자 OPTR:)은 마지막으로 누른 때부터 센다.
     */
    @Query("""
            select t.id as transferId, t.requestNo as requestNo, t.kind as kind, t.contractId as contractId,
                   l.id as lastStepId, l.type as stepType, f.requestedAt as since,
                   (select count(a) from TransferStep a
                     where a.transferId = t.id and a.type = l.type and a.id >= f.id
                       and a.alertedAt is not null) as alertCount
              from Transfer t
              join TransferStep l on l.transferId = t.id
              join TransferStep f on f.transferId = t.id
             where t.status in (com.br.trade.entity.TransferStatus.REQUESTED,
                                com.br.trade.entity.TransferStatus.UNKNOWN)
               and l.id = (select max(s.id) from TransferStep s where s.transferId = t.id)
               and f.id = coalesce(
                       (select max(o.id) from TransferStep o
                         where o.transferId = t.id and o.type = l.type and o.createdBy like 'OPTR:%'),
                       (select o.id from TransferStep o
                         where o.transferId = t.id and o.type = l.type and o.seq = 1))
               and f.requestedAt >= :from
               and f.requestedAt < :before
             order by f.requestedAt, t.id
            """)
    List<DelayedTransfer> findDelayed(Instant from, Instant before);

    interface DelayedTransfer {

        long getTransferId();

        String getRequestNo();

        TransferKind getKind();

        long getContractId();

        long getLastStepId();

        TransferStepType getStepType();

        Instant getSince();

        /** since 뒤에 보낸 같은 종류의 단계 중 이미 운영자에게 알린 것의 수 */
        long getAlertCount();
    }

    interface HeldReturn {

        long getTransferId();

        String getRequestNo();

        TransferKind getKind();

        /** 마지막 반환이 거절로 저장된 시각(단계의 수정 시각) */
        Instant getSince();
    }
}
