package com.br.trade.controller;

import com.br.common.auth.AuthUser;
import com.br.common.auth.CurrentUser;
import com.br.trade.dto.openbanking.RegistrationStartRequest;
import com.br.trade.dto.openbanking.RegistrationResponse;
import com.br.trade.service.AccountService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 오픈뱅킹 계좌 등록 공개 API (API-TR-11). API-TR-12 콜백은 TESTBED 단계(P6~P7)에서 추가.
 */
@RestController
@RequestMapping("/api/v1/openbanking")
@RequiredArgsConstructor
@Tag(name = "openbanking-registration", description = "계좌 등록 시작")
public class AccountController {

    private final AccountService accountService;

    @PostMapping("/registrations")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "API-TR-11 / F-TR-16 · F-USR-08-1 · F-USR-11 · 계좌 등록 시작")
    public RegistrationResponse startRegistration(
            @CurrentUser AuthUser user,
            @Valid @RequestBody RegistrationStartRequest request
    ) {
        return accountService.startRegistration(user, request);
    }
}
