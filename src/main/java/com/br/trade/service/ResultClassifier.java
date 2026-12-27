package com.br.trade.service;

import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferDelivery;
import com.br.trade.dto.openbanking.TransferOutcome;
import com.br.trade.dto.openbanking.TransferResult;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 이체 응답 코드로 결과를 판단하는 곳은 여기 하나다. 지금은 출금 기준이다.
 * 아는 값만 확정하고 나머지는 모두 모름이다(P2). 모르는 값을 거절로 보면 이미 나간 돈을 놓친다.
 */
@Component
public class ResultClassifier {

    private static final Set<String> REJECTED_CODES = Set.of("404", "410", "422", "423", "429");
    private static final Set<String> MAINTENANCE_CODES = Set.of("112", "113", "114", "142", "143");

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** STRICT가 아니면 2월 31일을 말일로 바꿔 읽는다. */
    private static final DateTimeFormatter API_TRAN_DTM =
            DateTimeFormatter.ofPattern("uuuuMMddHHmmssSSS").withResolverStyle(ResolverStyle.STRICT);

    public TransferResult classify(TransferAnswer answer) {
        if (answer.delivery() == TransferDelivery.NOT_SENT) {
            return new TransferResult(TransferOutcome.NOT_RECEIVED, null);
        }
        if (answer.delivery() != TransferDelivery.RECEIVED || answer.bankRspCode() == null) {
            return new TransferResult(TransferOutcome.UNKNOWN, null);
        }
        if ("A0000".equals(answer.rspCode()) && "000".equals(answer.bankRspCode())) {
            Instant completedAt = toInstant(answer.apiTranDtm());
            // 성공한 단계는 완료 시각이 꼭 있어야 저장된다. 시각이 없으면 결과조회로 다시 받는다
            return new TransferResult(completedAt == null ? TransferOutcome.UNKNOWN : TransferOutcome.SUCCEEDED, completedAt);
        }
        if ("A0002".equals(answer.rspCode()) && MAINTENANCE_CODES.contains(answer.bankRspCode())) {
            return new TransferResult(TransferOutcome.MAINTENANCE, null);
        }
        if (REJECTED_CODES.contains(answer.bankRspCode())) {
            return new TransferResult(TransferOutcome.REJECTED, null);
        }
        return new TransferResult(TransferOutcome.UNKNOWN, null);
    }

    /** 한국 시각 17자리를 UTC로. 없거나 못 읽으면 null. */
    private static Instant toInstant(String apiTranDtm) {
        if (apiTranDtm == null) {
            return null;
        }
        try {
            return LocalDateTime.parse(apiTranDtm, API_TRAN_DTM).atZone(KST).toInstant();
        } catch (DateTimeException e) {
            return null;
        }
    }
}
