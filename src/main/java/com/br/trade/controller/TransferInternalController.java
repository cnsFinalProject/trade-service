package com.br.trade.controller;

import com.br.common.web.GatewayHeaders;
import com.br.trade.dto.transfer.TransferPrecheckRequest;
import com.br.trade.dto.transfer.TransferPrecheckResponse;
import com.br.trade.dto.transfer.TransferReturnRetryRequest;
import com.br.trade.service.TransferPrecheckService;
import com.br.trade.service.TransferReturnRetryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 다른 서비스가 부르는 송금 내부 API. X-Service-Token은 common의 ServiceTokenInterceptor가 확인한다.
 * INT-TR-08은 admin이 운영자 권한을 확인하고 부르므로 여기서는 권한을 따로 보지 않는다.
 * INT-TR-07은 잔액을 짐작할 수 있는 답을 주므로 회원 요청을 대리하는 호출만 받는다(X-User-Id = userId, X-User-Role = USER).
 */
@RestController
@RequestMapping("/internal/transfers")
@RequiredArgsConstructor
@Tag(name = "transfer-internal", description = "서비스끼리 부르는 송금 내부 API")
public class TransferInternalController {

    private final TransferPrecheckService transferPrecheckService;
    private final TransferReturnRetryService transferReturnRetryService;

    @PostMapping("/precheck")
    @Operation(summary = "INT-TR-07 / F-TR-02 · F-TR-19 · F-TR-25 · 대여 송금 전 확인(돈은 움직이지 않음)")
    public TransferPrecheckResponse precheck(
            @Valid @RequestBody TransferPrecheckRequest request,
            @RequestHeader(name = GatewayHeaders.USER_ID, required = false) String requesterId,
            @RequestHeader(name = GatewayHeaders.USER_ROLE, required = false) String requesterRole) {
        MemberRequestVerifier.verify("INT-TR-07", request.userId(), requesterId, requesterRole);
        return transferPrecheckService.precheck(request.userId(), request.amount());
    }

    @PostMapping("/{transferId}/return-retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "INT-TR-08 / F-TR-22 · 반환 보류 송금을 보낸 사람의 지금 주계좌로 다시 반환")
    public void retryReturn(@PathVariable long transferId, @Valid @RequestBody TransferReturnRetryRequest request) {
        transferReturnRetryService.retry(transferId, request.operatorId());
    }
}
