package com.br.trade.client;

import com.br.trade.dto.contract.ContractPartyResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

/** contract-service 내부 API. 토큰 · 오류 변환 · 시간 제한은 {@link UserClient}와 같다. */
@FeignClient(name = "contract", url = "${br.contract.base-url}")
public interface ContractClient {

    /** INT-CTR-02 당사자와 상태 확인. */
    @GetMapping("/internal/contracts/{contractId}/parties")
    ContractPartyResponse getParty(@PathVariable("contractId") long contractId, @RequestParam("userId") long userId);
}
