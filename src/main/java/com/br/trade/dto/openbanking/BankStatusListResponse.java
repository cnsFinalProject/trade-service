package com.br.trade.dto.openbanking;

import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** INT-OB-05 참가은행 상태조회 응답 중 trade가 쓰는 칸만. */
@JsonNaming(SnakeCaseStrategy.class)
public record BankStatusListResponse(String rspCode, List<Bank> resList) {

    @JsonNaming(SnakeCaseStrategy.class)
    public record Bank(String bankCodeStd, String bankStatus) {

        /** Y만 열림이다. 나머지 값과 null은 모두 점검으로 본다. */
        public boolean isOpen() {
            return "Y".equals(bankStatus);
        }
    }
}
