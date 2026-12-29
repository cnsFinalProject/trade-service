package com.br.trade.controller;

import com.br.trade.dto.transfer.TransferFaultStartRequest;
import com.br.trade.service.TransferFaultService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 장애 시연을 켜는 내부 API. local · dev가 아니면 빈이 없어 404다.
 * X-Service-Token은 common의 ServiceTokenInterceptor가 확인한다. 회원 요청이 아니라 X-User-Id는 보지 않는다.
 */
@RestController
@RequestMapping("/internal/demo/transfer-faults")
@Profile({"local", "dev"})
@RequiredArgsConstructor
@Tag(name = "transfer-fault-internal", description = "장애 시연을 켜는 내부 API(local · dev 전용)")
public class TransferFaultInternalController {

    private final TransferFaultService transferFaultService;

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "INT-TR-09 / F-TR-21 · 고른 사람이 다음에 보내는 송금 1건의 고른 단계에 장애 켜기(10분)")
    public void start(@Valid @RequestBody TransferFaultStartRequest request) {
        transferFaultService.start(request.userId(), request.step(), request.fault());
    }
}
