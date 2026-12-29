package com.br.trade.dto.installment;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** API-TR-04 요청 본문. amount는 화면과 서버의 회차 금액이 같은지 보는 데만 쓴다. */
public record InstallmentRepayRequest(
        @NotBlank String approvalToken,
        @NotNull @Positive Long amount
) {

    /** 승인 토큰이 로그에 남지 않게 뺀다. */
    @Override
    public String toString() {
        return "InstallmentRepayRequest[amount=" + amount + "]";
    }
}
