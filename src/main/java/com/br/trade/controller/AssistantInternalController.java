package com.br.trade.controller;

import com.br.trade.dto.assistant.RepaymentOutlookResponse;
import com.br.trade.dto.assistant.TransactionListResponse;
import com.br.trade.service.AssistantQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 상환 일정 도우미(ai)만 부르는 내부 API. 서비스 토큰만 확인한다.
 * ai는 repayment-check를 받았을 때도 불러 그때는 회원 요청이 없다. 그래서 INT-TR-07처럼 X-User-Id를 요구하지 못한다.
 * TODO(결정필요): 토큰만으로 거래내역 · 잔액을 주는 것이라 ai 전용 토큰을 둘지 정한다.
 */
@RestController
@RequestMapping("/internal/users/{userId}")
@RequiredArgsConstructor
@Tag(name = "assistant-internal", description = "상환 일정 도우미가 부르는 내부 API")
public class AssistantInternalController {

    private final AssistantQueryService assistantQueryService;

    @GetMapping("/transactions")
    @Operation(summary = "INT-TR-03 / F-TR-18 · 도우미용 주계좌 거래내역 (25건씩, from · to 포함)")
    public TransactionListResponse getTransactions(
            @PathVariable long userId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) @Pattern(regexp = "[0-9]{1,18}") String cursor) {
        return assistantQueryService.getTransactions(userId, from, to, cursor);
    }

    @GetMapping("/repayment-outlook")
    @Operation(summary = "INT-TR-04 / F-AI-02 · 도우미용 빌린 계약의 다음 회차와 잔액")
    public RepaymentOutlookResponse getRepaymentOutlook(
            @PathVariable long userId, @RequestParam @Min(0) @Max(365) int days) {
        return assistantQueryService.getRepaymentOutlook(userId, days);
    }
}
