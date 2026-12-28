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
 * tb_rmt_t · 송금. 두 사람의 이름 · 핀테크이용번호 · 일정은 버튼을 누른 때 값이고 고치지 않는다.
 * 상태는 {@link com.br.trade.repository.TransferRepository}의 changeStatus · settle로만 바꾼다(P4).
 * 확인 기록 칸은 쓰는 단계에서 넣는다. 그전에는 DB에 기본값으로 남는다.
 */
@Entity
@Table(name = "tb_rmt_t")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Transfer extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "sn")
    private Long id;

    @Column(name = "dmnd_no", nullable = false, length = 36, columnDefinition = "char(36)")
    private String requestNo;

    @Column(name = "idem_key", nullable = false, length = 36, columnDefinition = "char(36)")
    private String idemKey;

    @Column(name = "ctrt_sn", nullable = false)
    private Long contractId;

    @Column(name = "doc_no", nullable = false, length = 40)
    private String contractNo;

    @Enumerated(EnumType.STRING)
    @Column(name = "prps_cd", nullable = false, length = 20)
    private TransferKind kind;

    /** 갚는 회차. 갚기면 반드시 있고 대여 송금이면 없다(DB CHECK) */
    @Column(name = "inst_sn")
    private Long installmentId;

    @Column(name = "sndr_mbr_sn", nullable = false)
    private Long senderId;

    @Column(name = "addrse_mbr_sn", nullable = false)
    private Long receiverId;

    @Column(name = "sndr_nm", nullable = false, length = 50)
    private String senderName;

    @Column(name = "addrse_nm", nullable = false, length = 50)
    private String receiverName;

    @Column(name = "tkmny_fntc_utztn_no", nullable = false, length = 24, columnDefinition = "char(24)")
    private String senderFintechUseNum;

    @Column(name = "dpst_fntc_utztn_no", nullable = false, length = 24, columnDefinition = "char(24)")
    private String receiverFintechUseNum;

    @Column(name = "amt", nullable = false)
    private long amount;

    // 받은 일정(ScheduleItem 목록)을 JSON으로 바꾼 글자. MariaDB의 JSON은 longtext다
    @Column(name = "schdl_cn", columnDefinition = "longtext")
    private String schedule;

    @Enumerated(EnumType.STRING)
    @Column(name = "stts_cd", nullable = false, length = 30)
    private TransferStatus status;

    @Column(name = "dmnd_dt", nullable = false)
    private Instant requestedAt;

    /** 실패 이유. FAILED여도 명세에 맞는 값이 없으면 비어 있다 */
    @Enumerated(EnumType.STRING)
    @Column(name = "fail_cd", length = 50)
    private TransferFailureCode failureCode;

    /** 입금 단계의 완료 시각. SUCCEEDED일 때만 있다 */
    @Column(name = "cmptn_dt")
    private Instant completedAt;

    @Builder
    private Transfer(String requestNo, String idemKey, Long contractId, String contractNo, TransferKind kind,
                     Long installmentId, Long senderId, Long receiverId, String senderName, String receiverName,
                     String senderFintechUseNum, String receiverFintechUseNum, long amount, String schedule,
                     Instant requestedAt) {
        this.requestNo = requestNo;
        this.idemKey = idemKey;
        this.contractId = contractId;
        this.contractNo = contractNo;
        this.kind = kind;
        this.installmentId = installmentId;
        this.senderId = senderId;
        this.receiverId = receiverId;
        this.senderName = senderName;
        this.receiverName = receiverName;
        this.senderFintechUseNum = senderFintechUseNum;
        this.receiverFintechUseNum = receiverFintechUseNum;
        this.amount = amount;
        this.schedule = schedule;
        this.status = TransferStatus.REQUESTED;
        this.requestedAt = requestedAt;
    }
}
