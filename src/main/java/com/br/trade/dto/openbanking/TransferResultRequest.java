package com.br.trade.dto.openbanking;

import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** INT-OB-03 이체결과조회 요청. 값은 모두 문자열이고 목록은 1건이다. */
@JsonNaming(SnakeCaseStrategy.class)
public record TransferResultRequest(String checkType, String tranDtime, String reqCnt, List<Item> reqList) {

    @JsonNaming(SnakeCaseStrategy.class)
    public record Item(String tranNo, String orgBankTranId, String orgBankTranDate, String orgTranAmt) {
    }
}
