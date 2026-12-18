package com.br.trade.dto.openbanking;

import java.time.Instant;

/**
 * API-TR-11 응답.
 * TESTBED일 때만 authorizeUrl · state · expiresAt을 채운다.
 * MOCK이면 registered=true, TESTBED이면 registered=false.
 */
public record StartRegistrationResponse(
        OpenBankingMode mode,
        String authorizeUrl,
        String state,
        Instant expiresAt,
        boolean registered
) {
}
