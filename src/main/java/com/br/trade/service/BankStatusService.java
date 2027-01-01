package com.br.trade.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.dto.openbanking.BankStatusListResponse.Bank;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 은행 점검을 판단하는 곳은 여기 하나다(F-TR-19, INT-OB-05).
 * 오픈뱅킹 호출이 DB 트랜잭션 안에 들어가지 않게 @Transactional을 걸지 않는다(P1).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BankStatusService {

    private final OpenBankingClient openBankingClient;

    /** 한 곳이라도 점검이면 true. 은행 코드가 비었거나 목록에 없으면 점검인지 알 수 없어 503이다. 상태조회는 한 번만 부른다. */
    public boolean isAnyUnderMaintenance(List<String> bankCodes) {
        List<Bank> banks = openBankingClient.getBankStatuses();
        boolean maintenance = false;
        for (String bankCode : bankCodes) {
            Bank bank = find(banks, bankCode).orElseThrow(() -> {
                log.warn("은행 상태를 확인하지 못함. 은행 코드가 비었거나 목록에 없음 bank={}", bankCode);
                return new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
            });
            maintenance |= !bank.isOpen();
        }
        return maintenance;
    }

    private static Optional<Bank> find(List<Bank> banks, String bankCode) {
        return banks.stream().filter(bank -> bankCode != null && bankCode.equals(bank.bankCodeStd())).findFirst();
    }
}
