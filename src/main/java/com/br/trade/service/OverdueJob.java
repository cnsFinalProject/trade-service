package com.br.trade.service;

import com.br.trade.dto.installment.SignalTarget;
import com.br.trade.entity.Installment;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.SignalHistoryRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.stereotype.Component;

/**
 * 연체 판정과 알림 신호. 언제 도는지는 {@link OverdueScheduler}가 정한다.
 * 잠금은 다른 빈에서 불러야 걸려서 나눴다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OverdueJob {

    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    static final String NOTIFY_LOCK = "overdue-notify";

    private final InstallmentRepository installmentRepository;
    private final SignalHistoryRepository historyRepository;
    private final OverdueService overdueService;

    /** 상환일이 지난 회차를 연체로 바꾼다. */
    @SchedulerLock(name = "overdue-judge", lockAtMostFor = "PT10M")
    public void judge(Clock clock) {
        judgeAll(LocalDate.now(clock.withZone(KST)));
    }

    /**
     * 판정을 한 번 더 하고 연체 신호와 상환일 신호를 보낸다.
     *
     * @param withOverdue 연체 신호도 보낼지. 오늘 이미 돌았으면 false다. 그때 갚는 중이라 건너뛴 회차는 다음 날 보낸다
     */
    @SchedulerLock(name = NOTIFY_LOCK, lockAtMostFor = "PT10M")
    public void signal(Clock clock, boolean withOverdue) {
        LocalDate today = LocalDate.now(clock.withZone(KST));
        judgeAll(today);
        if (withOverdue) {
            forEach(installmentRepository.findOverdueSignalTargets(),
                    target -> overdueService.signalOverdue(target, clock.instant()), SignalTarget::installmentId);
        }
        Set<Long> alerted = historyRepository.findDueAlertedInstallmentIds(today.atStartOfDay(KST).toInstant());
        List<LocalDate> dueDates = Stream.of(7, 5, 3, 1).map(today::plusDays).toList();
        List<SignalTarget> dueAlerts = installmentRepository.findDueAlertTargets(dueDates).stream()
                .filter(target -> !alerted.contains(target.installmentId())).toList();
        forEach(dueAlerts, overdueService::signalDueAlert, SignalTarget::installmentId);
    }

    private void judgeAll(LocalDate today) {
        forEach(installmentRepository.findOverdueCandidates(today), overdueService::judge, Installment::getId);
    }

    private static <T> void forEach(List<T> items, Consumer<T> work, ToLongFunction<T> id) {
        for (T item : items) {
            try {
                work.accept(item);
            } catch (RuntimeException e) {
                // 한 건 때문에 나머지가 멈추지 않게 한다. 예외 문장에 신호 내용이 들어갈 수 있어 종류만 남긴다
                log.error("연체 판정 · 신호 실패 installmentId={} {}", id.applyAsLong(item), e.getClass().getSimpleName());
            }
        }
    }
}
