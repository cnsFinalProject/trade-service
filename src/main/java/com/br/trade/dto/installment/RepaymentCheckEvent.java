package com.br.trade.dto.installment;

import java.time.LocalDate;

/** EVT-10 repayment-check 내용. userId는 갚을 사람(빌린 사람)이다. */
public record RepaymentCheckEvent(long userId, long contractId, long installmentId, LocalDate dueDate, long amount) {
}
