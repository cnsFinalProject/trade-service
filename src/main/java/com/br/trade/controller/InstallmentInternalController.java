package com.br.trade.controller;

import com.br.trade.dto.installment.RemainingInstallmentListResponse;
import com.br.trade.service.InstallmentQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 다른 서비스가 부르는 회차 내부 API. 부르는 곳은 contract · ai · notification이고,
 * 회원 요청이 아닐 때도 불러서 X-Service-Token만 확인한다(common의 ServiceTokenInterceptor).
 */
@RestController
@RequestMapping("/internal/contracts/{contractId}/installments")
@RequiredArgsConstructor
@Tag(name = "installment-internal", description = "서비스끼리 부르는 회차 내부 API")
public class InstallmentInternalController {

    private final InstallmentQueryService installmentQueryService;

    @GetMapping("/remaining")
    @Operation(summary = "INT-TR-02 / F-CTR-26 · F-CTR-27 · F-AI-04 · F-NTF-03-1 · F-NTF-03-2 · 남은 회차와 결과를 모르는 갚기")
    public RemainingInstallmentListResponse getRemaining(@PathVariable long contractId) {
        return installmentQueryService.getRemaining(contractId);
    }
}
