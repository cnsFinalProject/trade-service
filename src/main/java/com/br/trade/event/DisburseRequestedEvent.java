package com.br.trade.event;

import com.br.trade.dto.transfer.ScheduleItem;
import java.util.List;

/** EVT-02 대여 송금 시작(contract → trade). 숫자가 Long인 이유: 빠진 칸을 어느 칸인지 알 수 있게 직접 검사한다. */
public record DisburseRequestedEvent(
        String requestNo,
        String idemKey,
        Long contractId,
        String contractNo,
        Long amount,
        Party lender,
        Party borrower,
        List<ScheduleItem> schedule
) {

    public static final String TOPIC = "disburse-requested";

    public record Party(Long userId, String fintechUseNum, String name) {

        /** 이름 · 핀테크이용번호가 로그에 남지 않게 뺀다. */
        @Override
        public String toString() {
            return "Party[userId=" + userId + "]";
        }
    }
}
