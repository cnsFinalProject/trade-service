package com.br.trade.dto.admin;

import com.br.trade.entity.TransferKind;
import java.time.Instant;
import java.util.List;

/** INT-TR-06 응답. 이름 · 핀테크이용번호 · 금액은 넣지 않는다. */
public record TransferIssueListResponse(List<Item> items) {

    /**
     * @param since          멈추기 시작한 시각. 반환 보류는 마지막 반환이 거절된 시각, 늦어진 송금은 지금 단계 종류를 처음 보낸 시각(재반환은 누른 시각)
     * @param elapsedSeconds since부터 지금까지의 초
     */
    public record Item(Type type, long transferId, String requestNo, TransferKind kind, Instant since,
                       long elapsedSeconds, String reason) {
    }

    public enum Type {
        /** 30분 넘게 끝나지 않음. 1분 작업이 계속 이어 간다 */
        DELAYED,
        /** 반환이 거절돼 운영자가 다시 보내야 함 */
        RETURN_HELD
    }
}
