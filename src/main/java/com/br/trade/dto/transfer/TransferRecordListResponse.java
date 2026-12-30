package com.br.trade.dto.transfer;

import java.util.List;

/** API-TR-06 응답 */
public record TransferRecordListResponse(List<TransferRecordResponse> items) {
}
