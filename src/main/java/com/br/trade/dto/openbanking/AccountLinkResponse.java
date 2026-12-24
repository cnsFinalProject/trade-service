package com.br.trade.dto.openbanking;

import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** INT-OB-04 응답 중 trade가 쓰는 칸만. bankRspCode는 은행이 거절했을 때만 있다. 계좌 칸은 INT-TR-01이 user/me로 다시 읽으므로 받지 않는다. */
@JsonNaming(SnakeCaseStrategy.class)
public record AccountLinkResponse(String rspCode, String bankRspCode) {
}
