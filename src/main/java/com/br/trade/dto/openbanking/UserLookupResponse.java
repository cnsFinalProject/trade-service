package com.br.trade.dto.openbanking;

import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** INT-OB-06 응답. 거절이면 userSeqNo가 없다. */
@JsonNaming(SnakeCaseStrategy.class)
public record UserLookupResponse(String rspCode, String userSeqNo) {
}
