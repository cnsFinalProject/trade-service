package com.br.trade.service;

import com.br.trade.dto.openbanking.RegistrationPurpose;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * 로컬·단위 테스트용 state 저장.
 * TODO(P6): Valkey 구현으로 교체하고 이 빈은 local/test 프로필만 쓴다.
 */
@Component
public class InMemoryRegistrationStateStore implements RegistrationStateStore {

    private final Map<String, RegistrationState> states = new ConcurrentHashMap<>();

    @Override
    public void save(String state, long memberSn, RegistrationPurpose purpose, Instant expiresAt) {
        states.put(state, new RegistrationState(state, memberSn, purpose, expiresAt));
    }

    @Override
    public Optional<RegistrationState> find(String state) {
        return Optional.ofNullable(states.get(state));
    }

    @Override
    public void delete(String state) {
        states.remove(state);
    }
}
