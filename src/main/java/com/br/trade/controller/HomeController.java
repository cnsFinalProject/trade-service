package com.br.trade.controller;

import com.br.common.auth.AuthUser;
import com.br.common.auth.CurrentUser;
import com.br.trade.dto.home.CalendarResponse;
import com.br.trade.dto.home.SummaryResponse;
import com.br.trade.service.HomeQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import java.time.YearMonth;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/me")
@RequiredArgsConstructor
@Tag(name = "home", description = "홈 금액 요약 · 상환 일정")
public class HomeController {

    private final HomeQueryService homeQueryService;

    @GetMapping("/summary")
    @Operation(summary = "API-TR-01 / F-CTR-02 · F-TR-26 · 금액 요약 조회")
    public SummaryResponse getSummary(@CurrentUser AuthUser user,
                                      @RequestParam(defaultValue = "false") boolean includeCompleted) {
        return homeQueryService.getSummary(user.userId(), includeCompleted);
    }

    /** YearMonth로 바로 받으면 +12027-01 같은 값도 통과해 글자로 받아 검사한다. */
    @GetMapping("/calendar")
    @Operation(summary = "API-TR-02 / F-TR-01 · 상환 일정 조회")
    public CalendarResponse getCalendar(@CurrentUser AuthUser user,
                                        @RequestParam @Pattern(regexp = "[0-9]{4}-(0[1-9]|1[0-2])") String month) {
        return homeQueryService.getCalendar(user.userId(), YearMonth.parse(month));
    }
}
