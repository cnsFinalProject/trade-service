package com.br.trade.controller;

import com.br.common.auth.UserRole;
import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import lombok.extern.slf4j.Slf4j;

/** 회원 요청을 대신하는 내부 API(INT-TR-01 · 07)가 함께 쓰는 확인. X-User-Id = userId, X-User-Role = USER가 아니면 403이다. */
@Slf4j
final class MemberRequestVerifier {

    private MemberRequestVerifier() {
    }

    static void verify(String api, long userId, String requesterId, String requesterRole) {
        if (!String.valueOf(userId).equals(requesterId)) {
            log.warn("{} 거절: X-User-Id {}", api, requesterId == null || requesterId.isBlank() ? "없음" : "다름");
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        // 운영자 번호는 회원 번호와 따로 매겨져 같은 값일 수 있다
        if (!UserRole.USER.name().equals(requesterRole)) {
            log.warn("{} 거절: 역할 다름", api);
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
    }
}
