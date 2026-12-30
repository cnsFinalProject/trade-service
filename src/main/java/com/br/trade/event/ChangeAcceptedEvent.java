package com.br.trade.event;

import com.br.trade.dto.transfer.ScheduleItem;

import java.util.List;

/**
 * EVT-06 변경 적용(contract → trade). newSchedule은 변경 뒤 갚을 일정 전체다.
 * 숫자가 Long, Integer인 이유: 빠진 칸이 0으로 읽히지 않고 null로 남아야 걸러 낼 수 있다.
 */
public record ChangeAcceptedEvent(Long contractId, Long changeId, Integer version, String contractNo,
                                  List<ScheduleItem> newSchedule) {

    public static final String TOPIC = "change-accepted";
}
