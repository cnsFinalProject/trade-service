package com.br.trade.dto.assistant;

import java.time.LocalDate;
import java.util.List;

/** INT-TR-04 도우미용 갚기 전망의 계산 입력값. balance는 주계좌의 출금 가능 금액이다. */
public record RepaymentOutlookResponse(List<Item> items, long balance) {

    /** 계약마다 가장 먼저 갚을 회차 하나. 밀리지 않았으면 overdueDays가 0이다. */
    public record Item(long contractId, LocalDate nextDue, long amount, long overdueDays) {
    }
}
