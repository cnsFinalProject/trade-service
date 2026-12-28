package com.br.trade.event;

import com.br.trade.dto.transfer.TransferDisburseRequest;
import com.br.trade.service.TransferSendService;
import com.br.trade.service.TransferService;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * EVT-02를 받아 대여 송금을 접수하고 이체를 보낸다.
 * 트랜잭션을 붙이지 않는다. 접수가 커밋된 뒤, 트랜잭션 밖에서 은행을 부른다(P1).
 */
@Component
@RequiredArgsConstructor
public class DisburseRequestedListener {

    private final TransferService transferService;
    private final TransferSendService transferSendService;
    private final JsonMapper jsonMapper;

    @KafkaListener(topics = DisburseRequestedEvent.TOPIC)
    public void on(ConsumerRecord<String, String> record) {
        TransferDisburseRequest request = toRequest(read(record.value()));
        transferService.acceptDisbursement(record, request).ifPresent(transferSendService::send);
    }

    /** 다시 해도 같은 본문이라 IllegalArgumentException으로 바로 DLT에 보낸다. Jackson 예외에는 본문이 들어 있어 원인으로 붙이지 않는다. */
    private DisburseRequestedEvent read(String body) {
        DisburseRequestedEvent event = null;
        if (body != null) {
            try {
                event = jsonMapper.readValue(body, DisburseRequestedEvent.class);
            } catch (JacksonException e) {
                throw new IllegalArgumentException("disburse-requested 본문을 읽을 수 없습니다.");
            }
        }
        return required(event, "본문");
    }

    /** 일정은 여기서 보지 않는다. 일정이 없거나 틀리면 접수에서 실패를 알린다. */
    private static TransferDisburseRequest toRequest(DisburseRequestedEvent event) {
        return new TransferDisburseRequest(
                required(event.requestNo(), "requestNo"),
                required(event.idemKey(), "idemKey"),
                required(event.contractId(), "contractId"),
                required(event.contractNo(), "contractNo"),
                required(event.amount(), "amount"),
                toParty(event.lender(), "lender"),
                toParty(event.borrower(), "borrower"),
                event.schedule());
    }

    private static TransferDisburseRequest.Party toParty(DisburseRequestedEvent.Party party, String field) {
        required(party, field);
        return new TransferDisburseRequest.Party(
                required(party.userId(), field + ".userId"),
                required(party.fintechUseNum(), field + ".fintechUseNum"),
                required(party.name(), field + ".name"));
    }

    /** 문장에는 칸 이름만 쓰고 값은 쓰지 않는다. */
    private static <T> T required(T value, String field) {
        if (value == null || (value instanceof String text && !StringUtils.hasText(text))) {
            throw new IllegalArgumentException("disburse-requested 필수 칸이 비었습니다: " + field);
        }
        return value;
    }
}
