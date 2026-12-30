package com.br.trade.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.client.UserClient;
import com.br.trade.dto.user.TransferAccountResponse;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/** 송금에 쓸 회원의 지금 주계좌(INT-USR-05). 트랜잭션 밖에서 부른다(P1). */
@Service
@RequiredArgsConstructor
public class PrimaryAccountService {

    private static final int FINTECH_USE_NUM_LENGTH = 24;

    private final UserClient userClient;

    /**
     * 받지 못하면 이유와 상관없이 503이다. user의 오류(403 · 404 · 409)를 그대로 내보내면 부르는 쪽이 자기 권한이나 상태 문제로 잘못 읽는다.
     * logFailure에는 이유만 준다. 이름 · 핀테크이용번호는 들어가지 않는다.
     */
    public TransferAccountResponse get(long userId, Consumer<String> logFailure) {
        String reason;
        try {
            TransferAccountResponse account = userClient.getTransferAccount(userId);
            String fintechUseNum = account == null ? null : account.fintechUseNum();
            if (StringUtils.hasText(fintechUseNum) && fintechUseNum.length() == FINTECH_USE_NUM_LENGTH) {
                return account;
            }
            reason = "핀테크이용번호가 없거나 24자가 아님";
        } catch (BusinessException e) {
            reason = e.getErrorCode().name();
        } catch (RuntimeException e) {
            // 예외 문장에 응답 내용이 들어갈 수 있어 종류만 남긴다
            reason = e.getClass().getSimpleName();
        }
        logFailure.accept(reason);
        throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }
}
