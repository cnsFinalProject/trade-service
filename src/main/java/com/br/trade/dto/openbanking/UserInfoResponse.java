package com.br.trade.dto.openbanking;

import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** 사용자정보조회(GET /v2.0/user/me) 응답 중 trade가 쓰는 칸만. 거절이면 resList가 없다. */
@JsonNaming(SnakeCaseStrategy.class)
public record UserInfoResponse(String rspCode, List<Account> resList) {

    @JsonNaming(SnakeCaseStrategy.class)
    public record Account(String fintechUseNum, String bankCodeStd, String bankName, String accountNumMasked,
                          String accountHolderName) {
    }
}
