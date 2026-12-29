package com.br.trade.service;

import com.br.trade.dto.transfer.TransferFault;
import com.br.trade.entity.TransferStepType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/**
 * INT-TR-09 / F-TR-21 장애 시연. 켜 둔 장애를 그 사람이 다음에 보내는 송금 1건에만 준다.
 * local · dev가 아니면 빈이 없고, 송금은 장애 없이 나간다.
 * shortcut: 켠 상태가 서버 메모리에 있어 다시 켜면 사라지고 trade가 1대일 때만 맞다. 여러 대로 늘리면 Valkey로 옮긴다.
 */
@Slf4j
@Service
@Profile({"local", "dev"})
public class TransferFaultService {

    static final Duration VALID_FOR = Duration.ofMinutes(10);

    /** 켜 둔 장애. expiresAt이 되면 꺼진 것이다. */
    record Armed(TransferStepType step, TransferFault fault, Instant expiresAt) {
    }

    private final Map<Long, Armed> armedBySender = new ConcurrentHashMap<>();
    private final Clock clock;

    public TransferFaultService() {
        this(Clock.systemUTC());
    }

    TransferFaultService(Clock clock) {
        this.clock = clock;
    }

    /** 이미 켜 둔 것이 있으면 나중 것으로 바꾸고 10분도 새로 센다. */
    public void start(long senderId, TransferStepType step, TransferFault fault) {
        armedBySender.put(senderId, new Armed(step, fault, clock.instant().plus(VALID_FOR)));
        log.warn("장애 시연을 켬 userId={} step={} fault={}", senderId, step, fault);
    }

    /** 지우면서 가져온다. 같은 사람의 송금이 동시에 나가도 한 건만 받고, 시간이 지난 것도 여기서 지워진다. */
    Optional<Armed> take(long senderId, long transferId) {
        Armed armed = armedBySender.remove(senderId);
        if (armed == null || !clock.instant().isBefore(armed.expiresAt())) {
            return Optional.empty();
        }
        log.warn("장애 시연을 이 송금에 씀 userId={} step={} fault={} transferId={}",
                senderId, armed.step(), armed.fault(), transferId);
        return Optional.of(armed);
    }
}
