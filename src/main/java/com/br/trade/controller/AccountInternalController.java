package com.br.trade.controller;

import com.br.trade.dto.openbanking.BankAccountListResponse;
import com.br.trade.service.AccountQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 다른 서비스가 부르는 계좌 내부 API. X-Service-Token은 common의 ServiceTokenInterceptor가 확인한다.
 */
@RestController
@RequestMapping("/internal/bank")
@RequiredArgsConstructor
@Tag(name = "account-internal", description = "서비스끼리 부르는 계좌 내부 API")
public class AccountInternalController {

    private final AccountQueryService accountQueryService;

    @GetMapping("/accounts")
    @Operation(summary = "INT-TR-01 / F-USR-08-1 · F-TR-16 · 본인 명의 등록 계좌 목록")
    public BankAccountListResponse getAccounts(@RequestParam long userId) {
        return accountQueryService.getAccounts(userId);
    }
}
