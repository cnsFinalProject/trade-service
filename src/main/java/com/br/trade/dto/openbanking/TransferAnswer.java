package com.br.trade.dto.openbanking;

/** 이체 · 결과조회 호출의 답. 코드와 거래일시는 RECEIVED일 때만 있다. 성공 · 거절 판단은 ResultClassifier가 한다. */
public record TransferAnswer(TransferDelivery delivery, String rspCode, String bankRspCode, String apiTranDtm) {

    public static TransferAnswer without(TransferDelivery delivery) {
        return new TransferAnswer(delivery, null, null, null);
    }
}
