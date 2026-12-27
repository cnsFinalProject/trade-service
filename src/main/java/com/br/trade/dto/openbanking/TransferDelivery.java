package com.br.trade.dto.openbanking;

/**
 * 요청이 어디까지 갔나. 이체는 NOT_SENT만 돈이 안 움직인 것이 확실하고, NO_RESPONSE · CLIENT_ERROR는 결과를 모른다(P2).
 * 결과조회는 NOT_SENT여도 앞서 보낸 이체의 결과를 모른다.
 */
public enum TransferDelivery {
    /** HTTP 200이고 본문을 읽음 */
    RECEIVED,
    /** 연결 풀에서 빈 연결을 못 얻어 요청이 나가지 않음 */
    NOT_SENT,
    /** 시간 초과 · 연결 거절 · 끊김 · 3xx · 5xx · 깨진 본문 · 빈 본문 · 입금 · 결과조회 응답이 보낸 1건과 맞지 않음 */
    NO_RESPONSE,
    /** 4xx. 키 · 주소 설정 오류 */
    CLIENT_ERROR
}
