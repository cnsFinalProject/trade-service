package com.br.trade.dto.openbanking;

import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** INT-OB-02 입금이체 요청(입금 · 반환). 값은 모두 문자열이고 목록은 1건이다. 이름 · 적요 · 핀테크이용번호가 있어 로그에 남기지 않는다. */
@JsonNaming(SnakeCaseStrategy.class)
public record TransferDepositRequest(
        String cntrAccountType,
        String cntrAccountNum,
        String wdPrintContent,
        String nameCheckOption,
        String tranDtime,
        String reqCnt,
        List<Item> reqList
) {

    @JsonNaming(SnakeCaseStrategy.class)
    public record Item(
            String tranNo,
            String bankTranId,
            String fintechUseNum,
            String printContent,
            String tranAmt,
            String reqClientName,
            String reqClientNum,
            String transferPurpose
    ) {
    }
}
