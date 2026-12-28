package com.br.trade.dto.user;

/** INT-USR-05 송금용 주계좌. 예금주 실명과 핀테크이용번호가 있어 로그에 남기지 않는다. */
public record TransferAccountResponse(String fintechUseNum, String bankCode, String holderName) {

    /** 예금주 실명 · 핀테크이용번호가 로그에 남지 않게 뺀다. */
    @Override
    public String toString() {
        return "TransferAccountResponse[bankCode=" + bankCode + "]";
    }
}
