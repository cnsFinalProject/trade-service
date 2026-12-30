package com.br.trade.controller;

import com.br.common.auth.AuthUser;
import com.br.common.auth.CurrentUser;
import com.br.trade.dto.transfer.TransferRecordListResponse;
import com.br.trade.dto.transfer.TransferStatusResponse;
import com.br.trade.service.TransferQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "transfer", description = "송금 조회")
public class TransferController {

    private final TransferQueryService transferQueryService;

    @GetMapping("/transfers/{transferId}")
    @Operation(summary = "API-TR-05 / F-TR-02 · F-TR-04 · F-TR-23 · 송금 상태 조회")
    public TransferStatusResponse getTransfer(@CurrentUser AuthUser user, @PathVariable long transferId) {
        return transferQueryService.getTransfer(transferId, user.userId());
    }

    @GetMapping("/transfer-requests/{requestNo}")
    @Operation(summary = "API-TR-13 / F-TR-02 · 송금 요청 상태 조회")
    public TransferStatusResponse getTransferByRequestNo(@CurrentUser AuthUser user, @PathVariable String requestNo) {
        return transferQueryService.getTransferByRequestNo(requestNo, user.userId());
    }

    @GetMapping("/contracts/{contractId}/transfers")
    @Operation(summary = "API-TR-06 / F-TR-02 · F-TR-14 · 송금 내역 조회")
    public TransferRecordListResponse getTransfers(@CurrentUser AuthUser user, @PathVariable long contractId) {
        return transferQueryService.getTransfers(contractId, user.userId());
    }
}
