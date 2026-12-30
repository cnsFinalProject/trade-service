package com.br.trade.service;

import com.br.trade.repository.SignalHistoryRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

/** 연체 판정(00:05)과 알림 신호(09:00)를 매일 한국 시각에 돌린다. 알림 시각에 꺼져 있었으면 켜질 때 바로 한다. */
@Slf4j
@Component
public class OverdueScheduler {

    private final OverdueJob job;
    private final SignalHistoryRepository historyRepository;
    private final String notifyCron;

    public OverdueScheduler(OverdueJob job, SignalHistoryRepository historyRepository,
                            @Value("${br.overdue.notify-cron}") String notifyCron) {
        this.job = job;
        this.historyRepository = historyRepository;
        this.notifyCron = notifyCron;
    }

    @Scheduled(cron = "${br.overdue.judge-cron}", zone = "Asia/Seoul")
    public void judge() {
        job.judge(Clock.systemUTC());
    }

    @Scheduled(cron = "${br.overdue.notify-cron}", zone = "Asia/Seoul")
    public void signal() {
        job.signal(Clock.systemUTC(), true);
    }

    /** 끊긴 작업의 잠금(10분)이 남아 있으면 켜질 때는 건너뛰므로, 풀린 뒤에 한 번 더 한다. */
    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(initialDelay = 11, timeUnit = TimeUnit.MINUTES)
    public void catchUp() {
        try {
            catchUp(Clock.systemUTC());
        } catch (RuntimeException e) {
            // 여기서 던지면 서버가 꺼진다. 못 보낸 연체 신호는 다음 알림 시각에 나간다
            log.error("서버가 켜질 때 연체 판정 · 신호 실패", e);
        }
    }

    /** 오늘의 알림 시각이 지났을 때만 한다. 상환일 신호는 오늘 안 보낸 회차만, 연체 신호는 오늘 작업이 안 돌았을 때만 나간다. */
    void catchUp(Clock clock) {
        if (Scheduled.CRON_DISABLED.equals(notifyCron)) {
            return;
        }
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(OverdueJob.KST));
        // next는 준 시각보다 뒤를 찾으므로 00:00 설정도 잡히게 1나노초 앞에서 찾는다
        ZonedDateTime runAt = CronExpression.parse(notifyCron)
                .next(now.toLocalDate().atStartOfDay(OverdueJob.KST).minusNanos(1));
        if (runAt == null || now.isBefore(runAt)) {
            return;
        }
        Instant since = runAt.toInstant();
        job.signal(clock, !historyRepository.hasRunSince(OverdueJob.NOTIFY_LOCK, since));
    }
}
