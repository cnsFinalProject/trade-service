package com.br.trade.dto.openbanking;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.LocalDate;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * F-TR-18 거래내역조회 응답 중 trade가 쓰는 칸만. 거절이면 resList가 비어 있다.
 * TODO(결정필요): 칸 이름은 모의 오픈뱅킹의 가안이다. 바뀌면 여기도 같이 고친다.
 */
@JsonNaming(SnakeCaseStrategy.class)
public record AccountTransactionListResponse(
        String rspCode, String bankRspCode, String nextPageYn, String beforInquiryTraceInfo, List<Item> resList) {

    /** tranAmt는 늘 0보다 크고, 들어온 돈인지는 inoutType(입금 · 출금)으로 안다. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record Item(
            @JsonFormat(pattern = "yyyyMMdd") LocalDate tranDate, String inoutType, long tranAmt, String bankTranId) {

        /** 거래 금액이 로그에 남지 않게 뺀다. */
        @Override
        public String toString() {
            return "Item[bankTranId=" + bankTranId + "]";
        }
    }

    /** 거래내역이 로그에 남지 않게 뺀다. */
    @Override
    public String toString() {
        return "AccountTransactionListResponse[rspCode=" + rspCode + ", bankRspCode=" + bankRspCode + "]";
    }
}
