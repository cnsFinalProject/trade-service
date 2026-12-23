package com.br.trade.entity;

import com.br.common.persistence.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * tb_opbk_user_tkn_m · 회원과 오픈뱅킹 사용자 번호의 짝.
 * 토큰 칸(acs_tkn_enc 등)은 토큰을 켜는 단계(P6)에서 넣는다. 그전에는 DB에 NULL로 남는다.
 * 줄은 {@link com.br.trade.repository.OpenBankingUserTokenRepository#insertIfAbsent}로만 만든다.
 */
@Entity
@Table(name = "tb_opbk_user_tkn_m")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OpenBankingUserToken extends BaseTimeEntity {

    @Id
    @Column(name = "mbr_sn")
    private Long userId;

    @Column(name = "opbk_user_no", nullable = false, length = 10)
    private String userSeqNo;

    @Enumerated(EnumType.STRING)
    @Column(name = "stts_cd", nullable = false, length = 20)
    private OpenBankingTokenStatus status;
}
