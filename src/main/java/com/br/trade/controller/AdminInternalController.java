package com.br.trade.controller;

import com.br.trade.dto.admin.TransferIssueListResponse;
import com.br.trade.service.AdminQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** admin이 부르는 내부 조회 API. X-Service-Token만 확인한다(common의 ServiceTokenInterceptor). */
@RestController
@RequestMapping("/internal/admin")
@RequiredArgsConstructor
@Tag(name = "admin-internal", description = "admin이 부르는 내부 조회 API")
public class AdminInternalController {

    private final AdminQueryService adminQueryService;

    @GetMapping("/transfers/issues")
    @Operation(summary = "INT-TR-06 / F-ADM-06 · 처리 이상 건 목록(반환 보류, 30분 넘게 확인 중)")
    public TransferIssueListResponse getTransferIssues(@RequestParam(required = false) Instant since) {
        return adminQueryService.getTransferIssues(since);
    }
}
