package com.br.trade.client;

import com.br.trade.dto.user.PinApprovalConsumeRequest;
import com.br.trade.dto.user.PinApprovalConsumeResponse;
import com.br.trade.dto.user.TransferAccountResponse;
import com.br.trade.dto.user.UserSummaryResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * user-service 내부 API. X-Service-Token · 오류 변환은 common의 FeignCommonConfig,
 * 시간 제한(연결 1초 · 응답 2초)은 application.yaml에서 건다.
 */
@FeignClient(name = "user", url = "${br.user.base-url}")
public interface UserClient {

    /** INT-USR-01 회원 요약. */
    @GetMapping("/internal/users/{userId}/summary")
    UserSummaryResponse getSummary(@PathVariable("userId") long userId);

    /** INT-USR-05 송금용 주계좌(지금 주계좌). */
    @GetMapping("/internal/users/{userId}/transfer-account")
    TransferAccountResponse getTransferAccount(@PathVariable("userId") long userId);

    /** INT-USR-03 PIN 승인 토큰을 한 번 쓰고 없앤다. */
    @PostMapping("/internal/approvals/consume")
    PinApprovalConsumeResponse consumePinApproval(@RequestBody PinApprovalConsumeRequest request);
}
