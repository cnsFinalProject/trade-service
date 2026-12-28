package com.br.trade.dto.transfer;

import java.util.List;

/** 대여 송금 접수 값. 값은 송금 버튼을 누른 때의 것이다. schedule은 아직 검사하지 않은 값이다. */
public record TransferDisburseRequest(
        String requestNo,
        String idemKey,
        long contractId,
        String contractNo,
        long amount,
        Party sender,
        Party receiver,
        List<ScheduleItem> schedule
) {

    public record Party(long userId, String fintechUseNum, String name) {

        /** 이름 · 핀테크이용번호가 로그에 남지 않게 뺀다. */
        @Override
        public String toString() {
            return "Party[userId=" + userId + "]";
        }
    }
}
