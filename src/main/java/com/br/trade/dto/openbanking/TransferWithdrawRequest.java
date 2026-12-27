package com.br.trade.dto.openbanking;

import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** INT-OB-01 출금이체 요청. 값은 모두 문자열이다. 이름 · 적요 · 핀테크이용번호가 있어 로그에 남기지 않는다. */
@JsonNaming(SnakeCaseStrategy.class)
public record TransferWithdrawRequest(
        String bankTranId,
        String cntrAccountType,
        String cntrAccountNum,
        String dpsPrintContent,
        String fintechUseNum,
        String wdPrintContent,
        String tranAmt,
        String tranDtime,
        String reqClientName,
        String reqClientNum,
        String transferPurpose
) {
}
