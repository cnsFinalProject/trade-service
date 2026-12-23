package com.br.trade.repository;

import com.br.trade.entity.OpenBankingUserToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface OpenBankingUserTokenRepository extends JpaRepository<OpenBankingUserToken, Long> {

    /**
     * 짝을 새로 넣으면 1, 이 회원의 짝이 이미 있거나 이 사용자 번호가 다른 회원과 묶여 있으면 0.
     * ID를 직접 주는 엔티티라 save()는 먼저 들어온 줄을 덮어쓸 수 있어 쓰지 않는다. stts_cd는 DB 기본값 LINKED.
     * 엔티티를 거치지 않아 등록자 · 수정자(actor)는 부르는 쪽이 Auditor.current()로 넘긴다.
     */
    @Modifying
    @Query(value = """
            insert ignore into tb_opbk_user_tkn_m (mbr_sn, opbk_user_no, frst_rgtr_id, crt_dt, last_mdfr_id, mdfcn_dt)
            values (:userId, :userSeqNo, :actor, utc_timestamp(3), :actor, utc_timestamp(3))
            """, nativeQuery = true)
    int insertIfAbsent(long userId, String userSeqNo, String actor);
}
