package com.br.trade.entity;

/**
 * tb_opbk_user_tkn_m.stts_cd 값 (DB CHECK와 동일). 지금은 LINKED(사용자 번호만 연결, 토큰 없음)만 쓴다.
 */
public enum OpenBankingTokenStatus {
    LINKED,
    ACTIVE,
    REAUTH_REQUIRED
}
