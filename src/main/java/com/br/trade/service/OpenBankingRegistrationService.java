package com.br.trade.service;

import com.br.common.auth.AuthUser;
import com.br.trade.config.OpenBankingProperties;
import com.br.trade.dto.openbanking.OpenBankingMode;
import com.br.trade.dto.openbanking.RegistrationPurpose;
import com.br.trade.dto.openbanking.StartRegistrationRequest;
import com.br.trade.dto.openbanking.StartRegistrationResponse;
import com.br.trade.repository.OpenBankingUserTokenRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * API-TR-11 / F-TR-16 · F-USR-08-1 · F-USR-11.
 * API-TR-12(금결원 콜백)는 TESTBED 단계(P6~P7)에서 추가한다.
 */
@Service
@RequiredArgsConstructor
public class OpenBankingRegistrationService {

    private final OpenBankingProperties openBankingProperties;
    // TESTBED(P6~P7) 자리: 토큰 보관 · state 저장. MOCK에서는 쓰지 않는다.
    private final OpenBankingUserTokenRepository openBankingUserTokenRepository;
    private final RegistrationStateStore registrationStateStore;

    /**
     * API-TR-11: 계좌 등록 시작.
     * MOCK이면 금결원 화면 없이 registered=true, 웹뷰 칸(authorizeUrl · state · expiresAt)은 null.
     * MOCK은 상태를 바꾸지 않으므로 여러 번 불러도 같은 응답이다(멱등).
     */
    public StartRegistrationResponse startRegistration(AuthUser user, StartRegistrationRequest request) {
        if (openBankingProperties.mode() == OpenBankingMode.MOCK) {
            if (request.purpose() == RegistrationPurpose.CHANGE) {
                // TODO(3.6.1.2): INT-OB-04 POST /mock/accounts(모의 계좌 연결, 명세 v0.6.37)를 은행 A·B 각각 부른다. 이미 등록된 계좌는 같은 번호. open-banking-service 구현 뒤 붙임 (구현 계획 v6.10 1-0k)
            }
            return new StartRegistrationResponse(OpenBankingMode.MOCK, null, null, null, true);
        }
        // TODO(P6~P7): TESTBED authorizeUrl · state(Valkey 10분) 발급
        throw new UnsupportedOperationException("API-TR-11 TESTBED 미구현");
    }
}
