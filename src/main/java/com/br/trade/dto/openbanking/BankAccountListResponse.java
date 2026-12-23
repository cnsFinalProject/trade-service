package com.br.trade.dto.openbanking;

import java.util.List;

/**
 * INT-TR-01 응답.
 */
public record BankAccountListResponse(List<Item> items) {

    public record Item(
            String accountRef,
            String bankCode,
            String bankName,
            String productName,
            String maskedNumber,
            String holderName,
            String fintechUseNum
    ) {
    }
}
