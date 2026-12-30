package com.br.trade.service;

import com.br.common.event.EventPublisher;
import com.br.common.persistence.Auditor;
import com.br.trade.dto.installment.SignalTarget;
import com.br.trade.entity.Installment;
import com.br.trade.event.SignalEvent;
import com.br.trade.repository.InstallmentRepository;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 연체 판정과 신호를 회차 하나씩 저장한다. 한 건이 실패해도 앞의 것은 남는다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class OverdueService {

    private final InstallmentRepository installmentRepository;
    private final EventPublisher eventPublisher;

    @Transactional
    public void judge(Installment installment) {
        if (installmentRepository.markOverdue(installment.getId(), Auditor.current()) == 1) {
            log.info("회차 상태 installmentId={} contractId={} SCHEDULED → OVERDUE",
                    installment.getId(), installment.getContractId());
        }
    }

    /** 보낸 시각과 신호를 함께 저장한다. 그 사이 갚았거나 이미 보냈으면 0줄이라 보내지 않는다. */
    @Transactional
    public void signalOverdue(SignalTarget target, Instant now) {
        if (installmentRepository.markOverdueNotified(target.installmentId(), now, Auditor.current()) == 1) {
            publish(SignalEvent.overdue(target));
        }
    }

    @Transactional
    public void signalDueAlert(SignalTarget target) {
        publish(SignalEvent.dueAlert(target));
    }

    private void publish(SignalEvent signal) {
        eventPublisher.publish(SignalEvent.TOPIC, String.valueOf(signal.contractId()), signal);
        log.info("신호 저장 type={} installmentId={} contractId={}",
                signal.type(), signal.installmentId(), signal.contractId());
    }
}
