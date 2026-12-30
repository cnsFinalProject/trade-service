package com.br.trade.service;

import com.br.common.event.ProcessedEvents;
import com.br.common.persistence.Auditor;
import com.br.trade.dto.transfer.ScheduleItem;
import com.br.trade.entity.Installment;
import com.br.trade.entity.InstallmentStatus;
import com.br.trade.event.ChangeAcceptedEvent;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 두 사람이 서명한 변경 일정을 회차에 적용한다. 안 갚은 회차를 모두 닫고 새 버전 회차를 넣는다. 갚은 회차는 그대로 둔다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScheduleChangeService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final ProcessedEvents processedEvents;
    private final InstallmentRepository installmentRepository;
    private final TransferRepository transferRepository;
    private final OverdueService overdueService;

    /**
     * 다시 해도 같은 이벤트(일정 오류, 지난 버전)는 로그만 남기고 끝낸다.
     * 갚는 중이면 끝난 뒤 적용할 수 있으므로 예외를 던진다. 처리 기록도 함께 되돌아가 다시 받을 수 있다.
     */
    @Transactional
    public void apply(ConsumerRecord<?, ?> record, ChangeAcceptedEvent event) {
        if (!processedEvents.firstTime(record)) {
            return;
        }
        // 처리 기록과 잠금 사이에 다른 조회를 넣지 않는다. 먼저 읽으면 잠금을 기다린 뒤에도 옛 값을 본다
        List<Installment> installments = installmentRepository.findByContractIdForUpdate(event.contractId());
        if (installments.isEmpty()) {
            logRejected(event, "회차가 없음");
            return;
        }
        int currentVersion = installments.stream().mapToInt(Installment::getContractVersion).max().getAsInt();
        if (event.version() <= currentVersion) {
            log.warn("변경 일정 건너뜀 contractId={} changeId={} version={} 현재 version={}",
                    event.contractId(), event.changeId(), event.version(), currentVersion);
            return;
        }
        if (transferRepository.findPendingRepayment(event.contractId()).isPresent()) {
            throw new IllegalStateException("갚는 중이라 변경 일정을 적용할 수 없습니다. contractId="
                    + event.contractId() + " changeId=" + event.changeId());
        }

        List<Installment> unpaid = installments.stream()
                .filter(i -> i.getStatus() == InstallmentStatus.SCHEDULED || i.getStatus() == InstallmentStatus.OVERDUE)
                .toList();
        long remaining = unpaid.stream().mapToLong(Installment::getAmount).sum();
        String scheduleError = ScheduleValidator.findError(event.newSchedule(), remaining);
        if (scheduleError != null) {
            logRejected(event, scheduleError);
            return;
        }

        Map<String, Long> closedIds = unpaid.stream()
                .collect(Collectors.toMap(Installment::getLabel, Installment::getId));
        int closed = installmentRepository.supersedeUnpaid(event.contractId(), Auditor.current());
        if (closed != unpaid.size()) {
            throw new IllegalStateException("닫은 회차 수가 다릅니다. contractId=" + event.contractId()
                    + " changeId=" + event.changeId());
        }

        List<Installment> created = installmentRepository.saveAll(newInstallments(event, closedIds));
        LocalDate today = LocalDate.now(KST);
        created.stream().filter(i -> i.getDueDate().isBefore(today)).forEach(overdueService::judge);
        log.info("변경 일정 적용 contractId={} changeId={} version {} → {} 닫은 회차={} 새 회차={}",
                event.contractId(), event.changeId(), currentVersion, event.version(), closed, created.size());
    }

    private static List<Installment> newInstallments(ChangeAcceptedEvent event, Map<String, Long> closedIds) {
        List<Installment> installments = new ArrayList<>();
        for (ScheduleItem item : event.newSchedule()) {
            installments.add(Installment.builder()
                    .contractId(event.contractId())
                    .parentInstallmentId(closedIds.get(parentLabel(item.label())))
                    .contractVersion(event.version())
                    .contractNo(event.contractNo())
                    .installmentNo(installments.size() + 1)
                    .label(item.label())
                    .dueDate(item.dueDate())
                    .principal(item.amount())
                    .interest(0)
                    .build());
        }
        return installments;
    }

    /** 2-1의 상위는 2, 2-1-1의 상위는 2-1이다. 나누지 않은 이름은 빈 문자열이라 상위가 없다. */
    private static String parentLabel(String label) {
        return label.substring(0, Math.max(label.lastIndexOf('-'), 0));
    }

    private static void logRejected(ChangeAcceptedEvent event, String reason) {
        log.error("변경 일정을 적용하지 않음 contractId={} changeId={} version={} 이유={}",
                event.contractId(), event.changeId(), event.version(), reason);
    }
}
