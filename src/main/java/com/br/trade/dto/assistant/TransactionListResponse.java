package com.br.trade.dto.assistant;

import java.time.LocalDate;
import java.util.List;

/** INT-TR-03 도우미용 거래내역 한 쪽. 계좌번호와 상대 이름은 주지 않는다. 다음 쪽이 없으면 nextCursor가 null이다. */
public record TransactionListResponse(List<Item> items, String nextCursor) {

    /** direction은 IN(들어온 돈) · OUT(나간 돈), isBarobaro는 바로바로가 보낸 이체인지다. */
    public record Item(LocalDate date, long amount, String direction, boolean isBarobaro) {
    }
}
