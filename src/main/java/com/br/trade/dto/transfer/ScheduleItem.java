package com.br.trade.dto.transfer;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.time.LocalDate;

/**
 * 상환 일정 한 줄(EVT-02 schedule[]). 송금에 JSON으로 저장했다가 입금이 끝나면 회차로 만든다.
 * 칸 순서를 고정한다: 저장한 글자로 같은 요청인지 비교한다(P3).
 * amount가 Long인 이유: 값이 빠져도 본문 읽기가 아니라 일정 검사에서 걸리게 한다.
 */
@JsonPropertyOrder({"label", "dueDate", "amount"})
public record ScheduleItem(String label, LocalDate dueDate, Long amount) {
}
