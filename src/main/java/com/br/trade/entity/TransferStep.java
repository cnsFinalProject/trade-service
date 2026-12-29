package com.br.trade.entity;

import com.br.common.persistence.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * tb_rmt_stp_d · 송금 한 건 아래의 은행 요청 1건. 은행을 부르기 전에 REQUESTED로 먼저 저장한다(P1).
 * 결과는 {@link com.br.trade.repository.TransferStepRepository#finish}로만, 알린 시각은 markAlerted로만 바꾼다(P4).
 */
@Entity
@Table(name = "tb_rmt_stp_d")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TransferStep extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "sn")
    private Long id;

    @Column(name = "rmt_sn", nullable = false)
    private Long transferId;

    @Enumerated(EnumType.STRING)
    @Column(name = "stp_type_cd", nullable = false, length = 20)
    private TransferStepType type;

    /** 같은 종류 안의 차례. 1부터 */
    @Column(name = "stp_seq", nullable = false, columnDefinition = "smallint")
    private int seq;

    @Column(name = "bank_dlng_id", nullable = false, length = 20, columnDefinition = "char(20)")
    private String bankTranId;

    /** 출금 · 반환은 보낸 사람, 입금은 받는 사람 */
    @Column(name = "fntc_utztn_no", nullable = false, length = 24, columnDefinition = "char(24)")
    private String fintechUseNum;

    @Column(name = "amt", nullable = false)
    private long amount;

    @Enumerated(EnumType.STRING)
    @Column(name = "stts_cd", nullable = false, length = 20)
    private TransferStepStatus status;

    @Column(name = "dmnd_dt", nullable = false)
    private Instant requestedAt;

    /** 은행 거래 시각. SUCCEEDED일 때만 있고 그때는 반드시 있다(DB CHECK) */
    @Column(name = "cmptn_dt")
    private Instant completedAt;

    /** 30분 넘게 확인 중이라고 운영자에게 알린 시각 */
    @Column(name = "optr_noti_dt")
    private Instant alertedAt;

    @Builder
    private TransferStep(Long transferId, TransferStepType type, int seq, String bankTranId, String fintechUseNum,
                         long amount, Instant requestedAt) {
        this.transferId = transferId;
        this.type = type;
        this.seq = seq;
        this.bankTranId = bankTranId;
        this.fintechUseNum = fintechUseNum;
        this.amount = amount;
        this.status = TransferStepStatus.REQUESTED;
        this.requestedAt = requestedAt;
    }
}
