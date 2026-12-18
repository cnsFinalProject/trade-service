package com.br.trade.service;

import com.br.trade.dto.openbanking.RegistrationPurpose;
import java.time.Instant;
import java.util.Optional;

/**
 * API-TR-11 TESTBED용 state 저장소.
 * V2 DDL 주석: 인가 state는 표가 아니라 Valkey에 둔다(가안 10분).
 */
public interface RegistrationStateStore {

    void save(String state, long memberSn, RegistrationPurpose purpose, Instant expiresAt);

    Optional<RegistrationState> find(String state);

    void delete(String state);

    record RegistrationState(
            String state,
            long memberSn,
            RegistrationPurpose purpose,
            Instant expiresAt
    ) {
    }
}
