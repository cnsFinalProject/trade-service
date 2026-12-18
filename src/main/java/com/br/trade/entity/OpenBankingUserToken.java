package com.br.trade.entity;

import com.br.common.persistence.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * tb_opbk_user_tkn_m · 오픈뱅킹사용자토큰기본.
 * 회원과 금결원 사용자일련번호·사용자 토큰을 trade가 보관한다 (API-TR-12).
 */
@Entity
@Table(name = "tb_opbk_user_tkn_m")
public class OpenBankingUserToken extends BaseTimeEntity {

    @Id
    @Column(name = "mbr_sn", nullable = false)
    private Long memberSn;

    @Column(name = "opbk_user_no", nullable = false, length = 10)
    private String openBankingUserNo;

    @Column(name = "acs_tkn_enc", columnDefinition = "VARBINARY(2048)")
    private byte[] accessTokenEncrypted;

    @Column(name = "updt_tkn_enc", columnDefinition = "VARBINARY(2048)")
    private byte[] refreshTokenEncrypted;

    @Column(name = "scp_cn", length = 64)
    private String scope;

    @Column(name = "acs_expry_dt")
    private Instant accessExpiresAt;

    @Column(name = "updt_expry_dt")
    private Instant refreshExpiresAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "stts_cd", nullable = false, length = 20)
    private OpenBankingTokenStatus status = OpenBankingTokenStatus.LINKED;

    protected OpenBankingUserToken() {
    }

    public OpenBankingUserToken(Long memberSn, String openBankingUserNo) {
        this.memberSn = memberSn;
        this.openBankingUserNo = openBankingUserNo;
        this.status = OpenBankingTokenStatus.LINKED;
    }

    public Long getMemberSn() {
        return memberSn;
    }

    public String getOpenBankingUserNo() {
        return openBankingUserNo;
    }

    public byte[] getAccessTokenEncrypted() {
        return accessTokenEncrypted;
    }

    public byte[] getRefreshTokenEncrypted() {
        return refreshTokenEncrypted;
    }

    public String getScope() {
        return scope;
    }

    public Instant getAccessExpiresAt() {
        return accessExpiresAt;
    }

    public Instant getRefreshExpiresAt() {
        return refreshExpiresAt;
    }

    public OpenBankingTokenStatus getStatus() {
        return status;
    }

    /** 테스트베드에서 받은 사용자 토큰을 넣고 ACTIVE로 둔다. */
    public void activateWithTokens(
            byte[] accessTokenEncrypted,
            byte[] refreshTokenEncrypted,
            String scope,
            Instant accessExpiresAt,
            Instant refreshExpiresAt
    ) {
        this.accessTokenEncrypted = accessTokenEncrypted;
        this.refreshTokenEncrypted = refreshTokenEncrypted;
        this.scope = scope;
        this.accessExpiresAt = accessExpiresAt;
        this.refreshExpiresAt = refreshExpiresAt;
        this.status = OpenBankingTokenStatus.ACTIVE;
    }

    public void requireReauth() {
        this.status = OpenBankingTokenStatus.REAUTH_REQUIRED;
    }
}
