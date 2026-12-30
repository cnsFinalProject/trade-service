package com.br.trade.controller;

import com.br.common.auth.AuthUser;
import com.br.common.auth.CurrentUser;
import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.error.ErrorResponse;
import com.br.common.web.TraceIdFilter;
import com.br.trade.dto.installment.InstallmentListResponse;
import com.br.trade.dto.installment.InstallmentRepayRequest;
import com.br.trade.dto.installment.RepaymentResponse;
import com.br.trade.service.InstallmentQueryService;
import com.br.trade.service.RepaymentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "installment", description = "상환 회차")
public class InstallmentController {

    private static final Pattern UUID_FORMAT = Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

    private final InstallmentQueryService installmentQueryService;
    private final RepaymentService repaymentService;

    @GetMapping("/contracts/{contractId}/installments")
    @Operation(summary = "API-TR-03 / F-TR-26 · F-CTR-24 · F-TR-03 · F-TR-05 · 상환 회차 조회")
    public InstallmentListResponse getInstallments(@CurrentUser AuthUser user, @PathVariable long contractId,
                                                   @RequestParam(defaultValue = "false") boolean includeSuperseded) {
        return installmentQueryService.getInstallments(contractId, user.userId(), includeSuperseded);
    }

    @PostMapping("/installments/{installmentId}/repay")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "API-TR-04 / F-TR-04 · F-TR-05 · F-TR-25 · F-TR-26 · 상환 요청")
    public RepaymentResponse repay(@CurrentUser AuthUser user, @PathVariable long installmentId,
                                   @RequestHeader("Idempotency-Key") String idemKey,
                                   @Valid @RequestBody InstallmentRepayRequest request) {
        // UUID 타입으로 받으면 1-1-1-1-1 같은 값도 통과한다
        if (!UUID_FORMAT.matcher(idemKey).matches()) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }
        return repaymentService.repay(user.userId(), installmentId, idemKey, request);
    }

    /** 깨진 JSON의 예외 문장에는 본문 조각(승인 토큰)이 들어갈 수 있다. common 처리기는 그 문장을 로그에 남겨 여기서 답한다. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> handleUnreadableBody() {
        CommonErrorCode code = CommonErrorCode.VALIDATION_FAILED;
        log.info("{} 본문을 읽지 못함", code.name());
        return ResponseEntity.status(code.status())
                .body(new ErrorResponse(code.name(), code.message(), List.of(), Map.of(), TraceIdFilter.current()));
    }
}
