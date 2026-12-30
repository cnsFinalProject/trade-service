package com.br.trade.dto.home;

import com.br.trade.entity.InstallmentStatus;
import java.time.LocalDate;
import java.util.List;

/**
 * API-TR-02 응답.
 *
 * @param receiveTotal 그 달이 상환일인 받을 회차의 합(갚은 회차 포함, 밀린 회차 제외). repayTotal은 갚을 회차의 합
 * @param days         항목이 있는 날만, 날짜 순서
 */
public record CalendarResponse(long receiveTotal, long repayTotal, List<Day> days) {

    public enum Direction {
        RECEIVE,
        REPAY
    }

    public record Day(LocalDate date, List<Item> items) {
    }

    /** @param overdue 이 항목에 덧붙인 밀린 회차. 없으면 빈 목록 */
    public record Item(long contractId, long installmentId, String label, Direction direction, long amount,
                       InstallmentStatus status, String peerName, List<Overdue> overdue) {

        /** 이름이 로그에 남지 않게 뺀다. */
        @Override
        public String toString() {
            return "Item[contractId=" + contractId + ", installmentId=" + installmentId + "]";
        }
    }

    public record Overdue(long installmentId, String label, LocalDate dueDate, long amount) {
    }
}
