package com.br.trade.event;

import com.br.trade.config.OpenBankingProperties;
import com.br.trade.dto.transfer.TransferDisburseRequest;
import com.br.trade.service.TransferSendService;
import com.br.trade.service.TransferService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * EVT-02를 받아 대여 송금을 접수하고 이체를 보낸다.
 * 트랜잭션을 붙이지 않는다. 접수가 커밋된 뒤, 트랜잭션 밖에서 은행을 부른다(P1).
 * 기본은 꺼져 있다. 이유와 켜는 때는 application.yaml에 있다.
 */
@Component
@ConditionalOnProperty(name = "br.transfer.disburse-listener-enabled", havingValue = "true")
public class DisburseRequestedListener {

    private final TransferService transferService;
    private final TransferSendService transferSendService;
    private final JsonMapper jsonMapper;

    /** 주소나 키 없이 받으면 모든 송금이 모름으로 남으므로 시작을 멈춘다. */
    public DisburseRequestedListener(TransferService transferService, TransferSendService transferSendService,
                                     JsonMapper jsonMapper, OpenBankingProperties properties) {
        if (!StringUtils.hasText(properties.baseUrl()) || !StringUtils.hasText(properties.apiKey())) {
            throw new IllegalStateException("br.transfer.disburse-listener-enabled(DISBURSE_LISTENER_ENABLED)를 켜려면"
                    + " OPENBANKING_BASE_URL과 OPENBANKING_API_KEY가 모두 있어야 합니다.");
        }
        this.transferService = transferService;
        this.transferSendService = transferSendService;
        this.jsonMapper = jsonMapper;
    }

    @KafkaListener(topics = DisburseRequestedEvent.TOPIC)
    public void on(ConsumerRecord<String, String> record) {
        TransferDisburseRequest request = toRequest(read(record.value()));
        transferService.acceptDisbursement(record, request)
                .ifPresent(first -> transferSendService.sendNew(first, request.sender().userId()));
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
