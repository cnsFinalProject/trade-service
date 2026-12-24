package com.br.trade.service;

import com.br.common.auth.AuthUser;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.config.OpenBankingProperties;
import com.br.trade.dto.openbanking.RegistrationPurpose;
import com.br.trade.dto.openbanking.RegistrationStartRequest;
import com.br.trade.dto.openbanking.RegistrationResponse;
import com.br.trade.entity.OpenBankingUserToken;
import com.br.trade.repository.OpenBankingUserTokenRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * API-TR-11 / F-TR-16 · F-USR-08-1 · F-USR-11.
 * API-TR-12(금결원 콜백)는 TESTBED 단계(P6~P7)에서 추가한다.
 * 오픈뱅킹 호출이 DB 트랜잭션 안에 들어가지 않게 @Transactional을 걸지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountService {

    /**
     * 모의은행 A · B. trade는 지금 주계좌가 어느 은행인지 모르므로 둘 다 연결한다.
     * 이미 등록된 쪽은 같은 번호라 결과적으로 다른 쪽만 새로 등록된다.
     */
    private static final List<String> BANK_CODES = List.of("901", "902");

    private final OpenBankingProperties openBankingProperties;
    private final OpenBankingUserTokenRepository userTokenRepository;
    private final OpenBankingClient openBankingClient;

    /**
     * API-TR-11: 계좌 등록 시작.
     * 지금은 MOCK만 있다(TESTBED는 OpenBankingProperties가 시작할 때 막는다).
     * 금결원 화면 없이 registered=true, 웹뷰 칸(authorizeUrl · state · expiresAt)은 null.
     * 가입은 시드에 이미 등록된 계좌가 대상이라 부르는 곳이 없고, 변경은 다른 은행 계좌를 연결한 뒤 답한다.
     * 이미 연결된 계좌는 그대로라 여러 번 불러도 같은 응답이다(멱등).
     */
    public RegistrationResponse startRegistration(AuthUser user, RegistrationStartRequest request) {
        if (request.purpose() == RegistrationPurpose.CHANGE) {
            linkOtherBankAccount(user.userId());
        }
        return new RegistrationResponse(openBankingProperties.mode(), null, null, null, true);
    }

    /** 둘째 은행이 실패해도 첫 은행의 등록은 되돌리지 않는다. 다시 부르면 같은 번호를 주므로 이어서 끝난다. */
    private void linkOtherBankAccount(long userId) {
        OpenBankingUserToken linked = userTokenRepository.findById(userId).orElse(null);
        if (linked == null) {
            // 오류가 아니다: 짝은 후보 목록(INT-TR-01)이 만들고, 못 만들면 빈 목록을 준다
            log.info("오픈뱅킹 짝이 없어 계좌 연결을 건너뜀 userId={}", userId);
            return;
        }
        for (String bankCode : BANK_CODES) {
            if (openBankingClient.linkAccount(linked.getUserSeqNo(), bankCode)) {
                log.info("계좌 연결됨 userId={} bank={}", userId, bankCode);
            } else {
                log.info("등록할 계좌가 없는 은행이라 건너뜀 userId={} bank={}", userId, bankCode);
            }
        }
    }
}
