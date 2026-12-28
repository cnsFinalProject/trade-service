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
import lombok.Getter;
import lombok.NoArgsConstructor;

/** tb_rpmt_inst_d · 상환 회차. 지금은 남은 회차 조회(INT-TR-02)에 쓰는 칸만 있고, 회차를 만드는 칸은 3.5.5에서 넣는다. */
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

    /** 버전 안 정렬 순서. 화면에 보이는 회차 이름은 label이다 */
    @Column(name = "inst_no", nullable = false)
    private int installmentNo;

    /** 예: 2, 나눈 회차면 2-1 */
    @Column(name = "inst_indct_nm", nullable = false, length = 20)
    private String label;

    @Column(name = "dudt_ymd", nullable = false)
    private LocalDate dueDate;

    /** 원금 + 이자. DB가 계산하는 생성 칼럼이라 넣거나 고칠 수 없다 */
    @Column(name = "clm_amt", insertable = false, updatable = false)
    private long amount;

    @Enumerated(EnumType.STRING)
    @Column(name = "stts_cd", nullable = false, length = 20)
    private InstallmentStatus status;
}
