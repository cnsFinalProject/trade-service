package com.br.trade.event;

import com.br.trade.service.ScheduleChangeService;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * EVT-06을 받아 변경된 일정을 적용한다.
 * 읽을 수 없거나 필수 칸이 빈 이벤트는 다시 해도 같으므로 IllegalArgumentException으로 바로 DLT에 보낸다.
 * 예외 문장에는 칸 이름만 적고 본문은 적지 않는다.
 */
@Component
@RequiredArgsConstructor
public class ChangeAcceptedListener {

    private final ScheduleChangeService scheduleChangeService;
    private final JsonMapper jsonMapper;

    @KafkaListener(topics = ChangeAcceptedEvent.TOPIC)
    public void on(ConsumerRecord<String, String> record) {
        ChangeAcceptedEvent event = read(record.value());
        required(event, "본문");
        required(event.contractId(), "contractId");
        required(event.changeId(), "changeId");
        required(event.version(), "version");
        required(event.contractNo(), "contractNo");
        scheduleChangeService.apply(record, event);
    }

    private ChangeAcceptedEvent read(String body) {
        try {
            return jsonMapper.readValue(body, ChangeAcceptedEvent.class);
        } catch (JacksonException e) {
            // Jackson 예외 문장에는 본문이 섞이므로 원인으로 붙이지 않는다
            throw new IllegalArgumentException("change-accepted 본문을 읽을 수 없습니다.");
        }
    }

    private static void required(Object value, String field) {
        if (value == null || (value instanceof String text && text.isBlank())) {
            throw new IllegalArgumentException("change-accepted 필수 칸이 비었습니다: " + field);
        }
    }
}
