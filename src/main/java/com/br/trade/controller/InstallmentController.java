package com.br.trade.controller;

import com.br.common.auth.AuthUser;
import com.br.common.auth.CurrentUser;
import com.br.trade.dto.installment.InstallmentListResponse;
import com.br.trade.service.InstallmentQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/contracts/{contractId}/installments")
@RequiredArgsConstructor
@Tag(name = "installment", description = "상환 회차")
public class InstallmentController {

    private final InstallmentQueryService installmentQueryService;

    @GetMapping
    @Operation(summary = "API-TR-03 / F-TR-26 · F-CTR-24 · F-TR-03 · F-TR-05 · 상환 회차 조회")
    public InstallmentListResponse getInstallments(@CurrentUser AuthUser user, @PathVariable long contractId,
                                                   @RequestParam(defaultValue = "false") boolean includeSuperseded) {
        return installmentQueryService.getInstallments(contractId, user.userId(), includeSuperseded);
    }
}
