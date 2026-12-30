package com.br.trade.service;

import com.br.trade.dto.transfer.ScheduleItem;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 회차로 저장할 일정 검사. 대여 송금 접수와 변경 일정 적용이 같이 쓴다. */
final class ScheduleValidator {

    /** tb_rpmt_inst_d.inst_indct_nm의 CHECK(ck_rpmt_inst_indct)와 같은 모양이다. */
    private static final Pattern LABEL = Pattern.compile("[1-9][0-9]*(-[1-9][0-9]*)*");
    private static final int LABEL_MAX_LENGTH = 20;

    private ScheduleValidator() {
    }

    /**
     * 일정이 잘못된 이유. 올바르면 null이다. 입금이 끝난 뒤 회차를 저장하다 실패하지 않게 회차 표에 걸릴 값을 여기서 모두 막는다.
     * 지난 날짜인지는 보지 않는다.
     */
    static String findError(List<ScheduleItem> schedule, long amount) {
        if (schedule == null || schedule.isEmpty()) {
            return "일정이 없음";
        }
        Set<String> labels = new HashSet<>();
        LocalDate previous = null;
        long sum = 0;
        for (ScheduleItem item : schedule) {
            if (item == null) {
                return "빈 줄";
            }
            String label = item.label();
            if (label == null || label.length() > LABEL_MAX_LENGTH || !LABEL.matcher(label).matches()
                    || !labels.add(label)) {
                return "label";
            }
            LocalDate dueDate = item.dueDate();
            // DATE 칸은 1000 ~ 9999년만 받는다
            if (dueDate == null || dueDate.getYear() < 1000 || dueDate.getYear() > 9999
                    || (previous != null && !dueDate.isAfter(previous))) {
                return "dueDate";
            }
            // 남은 금액과 비교해 합이 long을 넘지 않는다
            if (item.amount() == null || item.amount() < 1 || item.amount() > amount - sum) {
                return "amount";
            }
            previous = dueDate;
            sum += item.amount();
        }
        return sum == amount ? null : "금액 합계";
    }
}
