package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferDelivery;
import com.br.trade.dto.openbanking.TransferOutcome;
import com.br.trade.dto.openbanking.TransferResult;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class ResultClassifierTest {

    private static final String API_TRAN_DTM = "20260101083000123";

    private final ResultClassifier classifier = new ResultClassifier();

    @Test
    void 성공이면_한국_시각_거래일시를_UTC_완료_시각으로_준다() {
        // 한국 1월 1일 08:30은 UTC로 전날 23:30이다
        assertThat(classify("A0000", "000", API_TRAN_DTM))
                .isEqualTo(new TransferResult(TransferOutcome.SUCCEEDED, Instant.parse("2025-12-31T23:30:00.123Z")));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "20260101083000", "202601010830001234", "20260231083000123", "20260101253000123", "2026-01-01T08:30:0"})
    void 성공_코드여도_거래일시가_없거나_못_읽으면_모름이다(String apiTranDtm) {
        assertThat(classify("A0000", "000", apiTranDtm)).isEqualTo(new TransferResult(TransferOutcome.UNKNOWN, null));
    }

    @ParameterizedTest(name = "{0} + {1} → {2}")
    @CsvSource(nullValues = "null", value = {
            "A0002, 404, REJECTED",
            "A0002, 410, REJECTED",
            "A0002, 422, REJECTED",
            "A0002, 423, REJECTED",
            "A0002, 429, REJECTED",
            "A0002, 112, MAINTENANCE",
            "A0002, 113, MAINTENANCE",
            "A0002, 114, MAINTENANCE",
            "A0002, 142, MAINTENANCE",
            "A0002, 143, MAINTENANCE",
            "A0001, 400, UNKNOWN",
            "A0007, '', UNKNOWN",
            "A0304, '', UNKNOWN",
            "A0326, '', UNKNOWN",
            // 모르는 값과 짝이 안 맞는 값
            "A0000, '', UNKNOWN",
            "A0000, null, UNKNOWN",
            "A0000, 113, UNKNOWN",
            "A0001, 000, UNKNOWN",
            "A0002, 000, UNKNOWN",
            "A0002, '', UNKNOWN",
            "A0002, 409, UNKNOWN",
            "A0002, 813, UNKNOWN", // 이체 응답에는 없는 값. 813은 결과조회에서만 뜻이 있다
            "A0002, 111, UNKNOWN",
            "A0002, 999, UNKNOWN",
            "A9999, 999, UNKNOWN",
            "null, null, UNKNOWN"})
    void 응답_코드를_다섯_가지로_나누고_성공이_아니면_완료_시각이_없다(String rspCode, String bankRspCode, TransferOutcome expected) {
        assertThat(classify(rspCode, bankRspCode, API_TRAN_DTM)).isEqualTo(new TransferResult(expected, null));
    }

    @ParameterizedTest
    @CsvSource({"NOT_SENT, NOT_RECEIVED", "NO_RESPONSE, UNKNOWN", "CLIENT_ERROR, UNKNOWN"})
    void 요청이_안_나간_것만_안_들어옴이고_답을_못_받은_것은_모름이다(TransferDelivery delivery, TransferOutcome expected) {
        assertThat(classifier.classify(TransferAnswer.without(delivery))).isEqualTo(new TransferResult(expected, null));
    }

    private TransferResult classify(String rspCode, String bankRspCode, String apiTranDtm) {
        return classifier.classify(new TransferAnswer(TransferDelivery.RECEIVED, rspCode, bankRspCode, apiTranDtm));
    }
}
