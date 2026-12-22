package com.br.trade.dto.openbanking;

import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** INT-OB-06 요청. userName은 실명이라 로그에 남기지 않는다. */
@JsonNaming(SnakeCaseStrategy.class)
public record UserLookupRequest(String userName) {
}
