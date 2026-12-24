package com.br.trade.dto.openbanking;

import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** INT-OB-04 요청. */
@JsonNaming(SnakeCaseStrategy.class)
public record AccountLinkRequest(String userSeqNo, String bankCodeStd) {
}
