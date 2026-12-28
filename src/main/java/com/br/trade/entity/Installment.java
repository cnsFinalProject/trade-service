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
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** tb_rpmt_inst_d · 상환 회차. 대여 송금의 입금이 끝나면 만든다. 갚은 금액 · 연체 알림 칸은 쓰는 단계에서 넣고, 그전에는 DB 기본값으로 남는다. */
@Entity
@Table(name = "tb_rpmt_inst_d")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Installment extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "sn")
    private Long id;

    @Column(name = "ctrt_sn", nullable = false)
    private Long contractId;

    /** 이 일정을 만든 차용증 버전. 처음 일정은 1 */
    @Column(name = "ctrt_ver_no", nullable = false)
    private int contractVersion;

    /** 이 버전의 차용증 번호 */
    @Column(name = "doc_no", nullable = false, length = 40)
    private String contractNo;

    /** 버전 안 정렬 순서. 화면에 보이는 회차 이름은 label이다 */
    @Column(name = "inst_no", nullable = false)
    private int installmentNo;

    /** 예: 2, 나눈 회차면 2-1 */
    @Column(name = "inst_indct_nm", nullable = false, length = 20)
    private String label;

    @Column(name = "dudt_ymd", nullable = false)
    private LocalDate dueDate;

    @Column(name = "prn_clm_amt", nullable = false)
    private long principal;

    @Column(name = "int_clm_amt", nullable = false)
    private long interest;

    /** 원금 + 이자. DB가 계산하는 생성 칼럼이라 넣거나 고칠 수 없다 */
    @Column(name = "clm_amt", insertable = false, updatable = false)
    private long amount;

    @Enumerated(EnumType.STRING)
    @Column(name = "stts_cd", nullable = false, length = 20)
    private InstallmentStatus status;

    @Builder
    private Installment(Long contractId, int contractVersion, String contractNo, int installmentNo, String label,
                        LocalDate dueDate, long principal, long interest) {
        this.contractId = contractId;
        this.contractVersion = contractVersion;
        this.contractNo = contractNo;
        this.installmentNo = installmentNo;
        this.label = label;
        this.dueDate = dueDate;
        this.principal = principal;
        this.interest = interest;
        this.status = InstallmentStatus.SCHEDULED;
    }
}
