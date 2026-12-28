package com.br.trade.service;

import com.br.common.event.EventPublisher;
import com.br.trade.dto.installment.RepaymentCheckEvent;
import com.br.trade.repository.InstallmentRepository;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** EVT-10. 매일 09:00(한국 시각)에 갚는 날이 7 · 5 · 3 · 1일 남은 안 갚은 회차를 도우미(ai)에 알린다. */
@Component
@RequiredArgsConstructor
public class RepaymentCheckPublisher {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final InstallmentRepository installmentRepository;
    private final EventPublisher eventPublisher;

    // 락을 5분은 쥐어 시계가 조금 다른 서버가 뒤이어 또 보내지 않게 한다.
    // shortcut: 09:00에 trade가 모두 꺼져 있으면 그날 것은 안 나간다. 빠지면 안 되는 알림이 되면 보낸 날짜를 저장한다.
    @Scheduled(cron = "0 0 9 * * *", zone = "Asia/Seoul")
    @SchedulerLock(name = "repayment-check", lockAtLeastFor = "PT5M")
    @Transactional
    public void publish() {
        LocalDate today = LocalDate.now(KST);
        List<LocalDate> dueDates = Stream.of(7, 5, 3, 1).map(today::plusDays).toList();
        for (RepaymentCheckEvent event : installmentRepository.findRepaymentChecks(dueDates)) {
            eventPublisher.publish("repayment-check", String.valueOf(event.contractId()), event);
        }
    }
}
