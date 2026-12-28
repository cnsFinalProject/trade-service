package com.br.trade.service;

import com.br.trade.entity.TransferStep;
import com.br.trade.repository.TransferStepRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** F-TR-23. 1분마다 끝나지 않은 송금을 찾아 이어 간다. 여러 대가 떠 있어도 한 대만 돈다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class TransferRecoveryScheduler {

    /** 방금 보낸 단계는 아직 답을 기다리는 중일 수 있어 묻지 않는다. */
    private static final Duration UNCONFIRMED_AFTER = Duration.ofMinutes(1);
    /** 잠금(10분)이 풀려 다른 서버와 겹치기 전에 끝낸다. */
    private static final Duration MAX_RUN = Duration.ofMinutes(8);

    private final TransferStepRepository stepRepository;
    private final TransferRecoveryService recoveryService;

    @Scheduled(cron = "${br.transfer.recovery-cron}")
    @SchedulerLock(name = "transfer-recovery", lockAtMostFor = "PT10M")
    public void run() {
        run(Clock.systemUTC());
    }

    /** 확정을 먼저 해, 은행에 안 들어간 것으로 정리된 입금 · 반환이 같은 바퀴에서 다시 나간다. */
    void run(Clock clock) {
        Instant start = clock.instant();
        Instant deadline = start.plus(MAX_RUN);
        forEach(stepRepository.findUnconfirmed(start.minus(UNCONFIRMED_AFTER)), recoveryService::confirm, clock, deadline);
        forEach(stepRepository.findResendable(), recoveryService::resend, clock, deadline);
        // 은행을 부르지 않아 짧다. 8분을 넘긴 바퀴에서도 알린다
        recoveryService.alertDelayed(clock.instant());
    }

    private static void forEach(List<TransferStep> steps, Consumer<TransferStep> work, Clock clock, Instant deadline) {
        for (TransferStep step : steps) {
            if (!clock.instant().isBefore(deadline)) {
                log.warn("확인 중 송금 정리가 {}분을 넘어 나머지는 다음 바퀴에 맡김", MAX_RUN.toMinutes());
                return;
            }
            try {
                work.accept(step);
            } catch (RuntimeException e) {
                // 한 건 때문에 나머지가 멈추지 않게 한다. 예외 문장에 요청 내용이 들어갈 수 있어 종류만 남긴다
                log.error("확인 중 송금을 정리하다 실패 transferId={} {}", step.getTransferId(), e.getClass().getSimpleName());
            }
        }
    }
}
