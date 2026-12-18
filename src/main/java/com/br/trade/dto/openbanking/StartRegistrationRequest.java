package com.br.trade.dto.openbanking;

import jakarta.validation.constraints.NotNull;

/**
 * API-TR-11 요청 본문.
 */
public record StartRegistrationRequest(
        @NotNull RegistrationPurpose purpose
) {
}
