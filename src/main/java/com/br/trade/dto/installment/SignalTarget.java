package com.br.trade.dto.installment;

import java.time.LocalDate;

/** 연체 · 상환일 신호(EVT-01)를 보낼 회차. 두 사람은 성공한 대여 송금에서 찾은 값이다. */
public record SignalTarget(long installmentId, long contractId, long lenderId, long borrowerId, String label,
                           LocalDate dueDate, long amount) {
}
