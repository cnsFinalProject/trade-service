package com.br.trade.service;

import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferDelivery;
import com.br.trade.dto.openbanking.TransferOutcome;
import com.br.trade.dto.openbanking.TransferResult;
import com.br.trade.entity.TransferStepType;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 이체 응답 코드로 결과를 판단하는 곳은 여기 하나다. 이체의 첫 응답은 classify, 이체결과조회의 응답은 classifyResult로 나눈다.
 * 아는 값만 확정하고 나머지는 모두 모름이다(P2). 모르는 값을 거절로 보면 이미 나간 돈을 놓친다.
 */
@Component
public class ResultClassifier {

    private static final Set<String> REJECTED_CODES = Set.of("404", "410", "422", "423");
    private static final Set<String> MAINTENANCE_CODES = Set.of("112", "113", "114", "142", "143");

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** STRICT가 아니면 2월 31일을 말일로 바꿔 읽는다. */
    private static final DateTimeFormatter API_TRAN_DTM =
            DateTimeFormatter.ofPattern("uuuuMMddHHmmssSSS").withResolverStyle(ResolverStyle.STRICT);

    /** 이체(출금 · 입금 · 반환)의 첫 응답. 429와 A0304만 단계 종류에 따라 다르다. */
    public TransferResult classify(TransferStepType stepType, TransferAnswer answer) {
        if (answer.delivery() == TransferDelivery.NOT_SENT) {
            return new TransferResult(TransferOutcome.NOT_RECEIVED, null);
        }
        if (answer.delivery() != TransferDelivery.RECEIVED) {
            return new TransferResult(TransferOutcome.UNKNOWN, null);
        }
        if ("A0304".equals(answer.rspCode())) {
            // 등록 계좌 없음. 입금 · 반환은 다시 보내도 풀리지 않아 거절이다. 은행 코드가 있으면 짝이 안 맞는 답이라 모름이다
            boolean rejected = stepType != TransferStepType.WITHDRAW && !StringUtils.hasLength(answer.bankRspCode());
            return new TransferResult(rejected ? TransferOutcome.REJECTED : TransferOutcome.UNKNOWN, null);
        }
        if (answer.bankRspCode() == null) {
            return new TransferResult(TransferOutcome.UNKNOWN, null);
        }
        if (isSuccess(answer)) {
            return succeeded(answer);
        }
        if ("A0002".equals(answer.rspCode()) && MAINTENANCE_CODES.contains(answer.bankRspCode())) {
            return new TransferResult(TransferOutcome.MAINTENANCE, null);
        }
        return rejectedOrUnknown(stepType, answer);
    }

    /**
     * 이체결과조회(INT-OB-03)의 응답. 첫 응답과 달리 813은 안 들어옴이다.
     * 요청이 안 나감 · 점검 · A0304는 조회가 안 된 것일 뿐, 앞서 보낸 이체의 결과가 아니라서 모름이다(P2).
     */
    public TransferResult classifyResult(TransferStepType stepType, TransferAnswer answer) {
        if (answer.delivery() != TransferDelivery.RECEIVED
                || "A0304".equals(answer.rspCode())
                || answer.bankRspCode() == null) {
            return new TransferResult(TransferOutcome.UNKNOWN, null);
        }
        if (isSuccess(answer)) {
            return succeeded(answer);
        }
        if ("813".equals(answer.bankRspCode())) {
            return new TransferResult(TransferOutcome.NOT_RECEIVED, null);
        }
        return rejectedOrUnknown(stepType, answer);
    }

    private static boolean isSuccess(TransferAnswer answer) {
        return "A0000".equals(answer.rspCode()) && "000".equals(answer.bankRspCode());
    }

    /** 성공한 단계는 완료 시각이 꼭 있어야 저장된다. 시각이 없으면 모름으로 두고 결과조회로 다시 받는다. */
    private static TransferResult succeeded(TransferAnswer answer) {
        Instant completedAt = toInstant(answer.apiTranDtm());
        return new TransferResult(completedAt == null ? TransferOutcome.UNKNOWN : TransferOutcome.SUCCEEDED, completedAt);
    }

    private static TransferResult rejectedOrUnknown(TransferStepType stepType, TransferAnswer answer) {
        return isRejected(stepType, answer)
                ? new TransferResult(TransferOutcome.REJECTED, null, answer.bankRspCode())
                : new TransferResult(TransferOutcome.UNKNOWN, null);
    }

    /** 429(하루 한도)는 출금에만 있다. */
    private static boolean isRejected(TransferStepType stepType, TransferAnswer answer) {
        return REJECTED_CODES.contains(answer.bankRspCode())
                || (stepType == TransferStepType.WITHDRAW && "429".equals(answer.bankRspCode()));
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
