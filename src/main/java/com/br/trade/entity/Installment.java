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
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** tb_rpmt_inst_d · 상환 회차. 대여 송금의 입금이 끝나면 만든다. 갚음은 {@link com.br.trade.repository.InstallmentRepository#markPaid}로만, 연체는 markOverdue로만, 변경으로 닫기는 supersedeUnpaid로만 바꾼다(P4). */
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

    /** 나누기 전 회차. 처음 일정이거나 이름이 그대로면 null */
    @Column(name = "up_inst_sn")
    private Long parentInstallmentId;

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

    /** 갚은 원금 · 이자. 나눠 갚기가 없어 PAID면 청구한 값과 같고 아니면 0이다(DB CHECK) */
    @Column(name = "pay_prn_amt", nullable = false)
    private long paidPrincipal;

    @Column(name = "pay_int_amt", nullable = false)
    private long paidInterest;

    @Enumerated(EnumType.STRING)
    @Column(name = "stts_cd", nullable = false, length = 20)
    private InstallmentStatus status;

    /** 연체 신호를 보낸 시각. 회차마다 한 번이라 비어 있을 때만 보낸다 */
    @Column(name = "arg_noti_sndng_dt")
    private Instant overdueNotifiedAt;

    @Builder
    private Installment(Long contractId, Long parentInstallmentId, int contractVersion, String contractNo,
                        int installmentNo, String label, LocalDate dueDate, long principal, long interest) {
        this.contractId = contractId;
        this.parentInstallmentId = parentInstallmentId;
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
