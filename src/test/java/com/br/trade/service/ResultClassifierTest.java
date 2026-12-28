package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferDelivery;
import com.br.trade.dto.openbanking.TransferOutcome;
import com.br.trade.dto.openbanking.TransferResult;
import com.br.trade.entity.TransferStepType;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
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
        assertThat(classify(rspCode, bankRspCode, API_TRAN_DTM)).isEqualTo(result(expected, bankRspCode));
    }

    @ParameterizedTest
    @CsvSource({"NOT_SENT, NOT_RECEIVED", "NO_RESPONSE, UNKNOWN", "CLIENT_ERROR, UNKNOWN"})
    void 요청이_안_나간_것만_안_들어옴이고_답을_못_받은_것은_모름이다(TransferDelivery delivery, TransferOutcome expected) {
        assertThat(classifier.classify(TransferStepType.WITHDRAW, TransferAnswer.without(delivery))).isEqualTo(new TransferResult(expected, null));
    }

    @ParameterizedTest(name = "{0} + {1} → 출금 {2}, 입금 · 반환 {3}")
    @CsvSource(nullValues = "null", value = {
            "A0002, 429, REJECTED, UNKNOWN",
            "A0304, '', UNKNOWN, REJECTED",
            "A0304, null, UNKNOWN, REJECTED",
            "A0304, 000, UNKNOWN, UNKNOWN",
            "A0304, 404, UNKNOWN, UNKNOWN",
            // 아래는 종류와 상관없이 같다
            "A0002, 404, REJECTED, REJECTED",
            "A0002, 410, REJECTED, REJECTED",
            "A0002, 422, REJECTED, REJECTED",
            "A0002, 423, REJECTED, REJECTED",
            "A0002, 113, MAINTENANCE, MAINTENANCE",
            "A0002, 143, MAINTENANCE, MAINTENANCE",
            "A0001, 400, UNKNOWN, UNKNOWN",
            "A0326, '', UNKNOWN, UNKNOWN",
            "A0007, '', UNKNOWN, UNKNOWN",
            "A0007, null, UNKNOWN, UNKNOWN"})
    void 하루_한도는_출금만_등록_계좌_없음은_입금과_반환만_거절이다(
            String rspCode, String bankRspCode, TransferOutcome withdraw, TransferOutcome depositOrReturn) {
        TransferAnswer answer = new TransferAnswer(TransferDelivery.RECEIVED, rspCode, bankRspCode, API_TRAN_DTM);

        assertThat(classifier.classify(TransferStepType.WITHDRAW, answer)).isEqualTo(result(withdraw, bankRspCode));
        assertThat(classifier.classify(TransferStepType.DEPOSIT, answer)).isEqualTo(result(depositOrReturn, bankRspCode));
        assertThat(classifier.classify(TransferStepType.RETURN, answer)).isEqualTo(result(depositOrReturn, bankRspCode));
    }

    @ParameterizedTest
    @EnumSource(names = {"DEPOSIT", "RETURN"})
    void 입금과_반환도_성공이면_완료_시각이_있고_안_나간_것은_안_들어옴이다(TransferStepType stepType) {
        assertThat(classifier.classify(stepType, new TransferAnswer(TransferDelivery.RECEIVED, "A0000", "000", API_TRAN_DTM)))
                .isEqualTo(new TransferResult(TransferOutcome.SUCCEEDED, Instant.parse("2025-12-31T23:30:00.123Z")));
        assertThat(classifier.classify(stepType, TransferAnswer.without(TransferDelivery.NOT_SENT)).outcome())
                .isEqualTo(TransferOutcome.NOT_RECEIVED);
    }

    @ParameterizedTest
    @EnumSource
    void 결과조회가_성공이면_조회_응답의_거래일시가_완료_시각이다(TransferStepType stepType) {
        assertThat(classifier.classifyResult(stepType, received("A0000", "000", API_TRAN_DTM)))
                .isEqualTo(new TransferResult(TransferOutcome.SUCCEEDED, Instant.parse("2025-12-31T23:30:00.123Z")));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "20260101083000", "20260231083000123"})
    void 결과조회가_성공_코드여도_거래일시가_없거나_못_읽으면_모름이다(String apiTranDtm) {
        assertThat(classifier.classifyResult(TransferStepType.DEPOSIT, received("A0000", "000", apiTranDtm)))
                .isEqualTo(new TransferResult(TransferOutcome.UNKNOWN, null));
    }

    @ParameterizedTest(name = "{0} + {1} → 출금 {2}, 입금 · 반환 {3}")
    @CsvSource(nullValues = "null", value = {
            "A0002, 813, NOT_RECEIVED, NOT_RECEIVED",
            "A0002, 404, REJECTED, REJECTED",
            "A0002, 410, REJECTED, REJECTED",
            "A0002, 422, REJECTED, REJECTED",
            "A0002, 423, REJECTED, REJECTED",
            "A0002, 429, REJECTED, UNKNOWN",
            "A0001, 400, UNKNOWN, UNKNOWN",
            "A0002, 112, UNKNOWN, UNKNOWN",
            "A0002, 113, UNKNOWN, UNKNOWN",
            "A0002, 114, UNKNOWN, UNKNOWN",
            "A0002, 142, UNKNOWN, UNKNOWN",
            "A0002, 143, UNKNOWN, UNKNOWN",
            "A0304, '', UNKNOWN, UNKNOWN",
            "A0304, null, UNKNOWN, UNKNOWN",
            "A0304, 404, UNKNOWN, UNKNOWN",
            "A0304, 813, UNKNOWN, UNKNOWN",
            // 모르는 값과 짝이 안 맞는 값
            "A0002, 000, UNKNOWN, UNKNOWN",
            "A0000, null, UNKNOWN, UNKNOWN",
            "A0007, '', UNKNOWN, UNKNOWN",
            "A0002, 999, UNKNOWN, UNKNOWN",
            "null, null, UNKNOWN, UNKNOWN"})
    void 결과조회_응답을_나누고_성공이_아니면_완료_시각이_없다(
            String rspCode, String bankRspCode, TransferOutcome withdraw, TransferOutcome depositOrReturn) {
        TransferAnswer answer = received(rspCode, bankRspCode, API_TRAN_DTM);

        assertThat(classifier.classifyResult(TransferStepType.WITHDRAW, answer)).isEqualTo(result(withdraw, bankRspCode));
        assertThat(classifier.classifyResult(TransferStepType.DEPOSIT, answer)).isEqualTo(result(depositOrReturn, bankRspCode));
        assertThat(classifier.classifyResult(TransferStepType.RETURN, answer)).isEqualTo(result(depositOrReturn, bankRspCode));
    }

    @ParameterizedTest(name = "{0} {1} + {2} → 첫 응답 {3}, 결과조회 {4}")
    @CsvSource(nullValues = "null", value = {
            "RECEIVED, A0002, 813, UNKNOWN, NOT_RECEIVED",
            "NOT_SENT, null, null, NOT_RECEIVED, UNKNOWN",
            "RECEIVED, A0002, 113, MAINTENANCE, UNKNOWN",
            "RECEIVED, A0002, 143, MAINTENANCE, UNKNOWN",
            "RECEIVED, A0304, '', REJECTED, UNKNOWN",
            // 답을 못 받은 것은 둘 다 모름이다
            "NO_RESPONSE, null, null, UNKNOWN, UNKNOWN",
            "CLIENT_ERROR, null, null, UNKNOWN, UNKNOWN"})
    void 같은_답이라도_이체의_첫_응답과_결과조회의_뜻이_다르다(TransferDelivery delivery, String rspCode, String bankRspCode,
                                             TransferOutcome first, TransferOutcome inquired) {
        TransferAnswer answer = new TransferAnswer(delivery, rspCode, bankRspCode, null);

        assertThat(classifier.classify(TransferStepType.DEPOSIT, answer)).isEqualTo(result(first, bankRspCode));
        assertThat(classifier.classifyResult(TransferStepType.DEPOSIT, answer)).isEqualTo(result(inquired, bankRspCode));
    }

    /** 거절이면 은행 코드가 함께 나온다. 은행 코드가 빈 거절(A0304)과 거절이 아닌 결과에는 없다. */
    private static TransferResult result(TransferOutcome outcome, String bankRspCode) {
        boolean hasCode = outcome == TransferOutcome.REJECTED && bankRspCode != null && !bankRspCode.isEmpty();
        return new TransferResult(outcome, null, hasCode ? bankRspCode : null);
    }

    private static TransferAnswer received(String rspCode, String bankRspCode, String apiTranDtm) {
        return new TransferAnswer(TransferDelivery.RECEIVED, rspCode, bankRspCode, apiTranDtm);
    }

    private TransferResult classify(String rspCode, String bankRspCode, String apiTranDtm) {
        return classifier.classify(TransferStepType.WITHDRAW, new TransferAnswer(TransferDelivery.RECEIVED, rspCode, bankRspCode, apiTranDtm));
    }
}
