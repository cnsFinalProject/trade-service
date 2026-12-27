package com.br.trade.dto.openbanking;

import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** INT-OB-02 입금이체 응답 중 trade가 쓰는 칸만. INT-OB-03 이체결과조회의 응답도 모양이 같아 함께 쓴다. */
@JsonNaming(SnakeCaseStrategy.class)
public record TransferDepositResponse(String apiTranDtm, String rspCode, List<Item> resList) {

    @JsonNaming(SnakeCaseStrategy.class)
    public record Item(String bankTranId, String bankRspCode) {
    }
}
