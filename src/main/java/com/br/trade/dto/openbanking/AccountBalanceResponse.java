package com.br.trade.dto.openbanking;

import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** INT-OB-07 잔액조회 응답 중 trade가 쓰는 칸만. 값은 모두 문자열이고, 거절이면 availableAmt가 비어 있다. */
@JsonNaming(SnakeCaseStrategy.class)
public record AccountBalanceResponse(String rspCode, String bankRspCode, String availableAmt) {

    /** 잔액이 로그에 남지 않게 뺀다. */
    @Override
    public String toString() {
        return "AccountBalanceResponse[rspCode=" + rspCode + ", bankRspCode=" + bankRspCode + "]";
    }
}
