package com.br.trade.dto.contract;

/** INT-CTR-02 당사자 확인. trade가 쓰는 칸만 받는다. 당사자가 아니어도 오류가 아니라 isParty가 false로 온다. */
public record ContractPartyResponse(boolean isParty, boolean disbursed) {
}
