package com.br.trade.dto.transfer;

/** 장애 시연(F-TR-21) 종류. 이름 그대로 X-Mock-Fault 헤더 값이 되고, 장애는 모의 오픈뱅킹이 낸다. */
public enum TransferFault {
    /** 거절 */
    REJECT,
    /** 은행에 닿지 않고 응답도 없음 */
    NO_RESPONSE_BEFORE,
    /** 은행이 처리했지만 응답이 없음 */
    NO_RESPONSE_AFTER,
    /** 응답이 없고 요청이 은행에 늦게 도착 */
    LATE
}
