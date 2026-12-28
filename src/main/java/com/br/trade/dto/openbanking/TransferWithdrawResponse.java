package com.br.trade.dto.openbanking;

import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** INT-OB-01 출금이체 응답 중 trade가 쓰는 칸만. */
@JsonNaming(SnakeCaseStrategy.class)
public record TransferWithdrawResponse(String apiTranDtm, String rspCode, String bankTranId, String bankRspCode) {
}
