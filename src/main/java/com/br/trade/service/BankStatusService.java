package com.br.trade.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.dto.openbanking.BankStatusListResponse.Bank;
import com.br.trade.dto.openbanking.UserInfoResponse;
import com.br.trade.dto.transfer.TransferDisburseRequest.Party;
import com.br.trade.entity.OpenBankingUserToken;
import com.br.trade.repository.OpenBankingUserTokenRepository;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 은행 점검을 판단하는 곳은 여기 하나다(F-TR-19, INT-OB-05).
 * 핀테크이용번호 · 사용자 번호(user_seq_no)는 로그에 남기지 않는다.
 * 오픈뱅킹 호출이 DB 트랜잭션 안에 들어가지 않게 @Transactional을 걸지 않는다(P1).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BankStatusService {

    private final OpenBankingClient openBankingClient;
    private final OpenBankingUserTokenRepository userTokenRepository;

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

    /**
     * 대여 송금의 출금 직전에 받는 사람 은행이 점검인지 본다. 은행 코드는 저장하지 않아, 점검인 은행이 있을 때만 사용자정보조회로 찾는다.
     * 확인하지 못하면 예외 없이 false다. 입금 때 점검이면 은행이 열린 뒤 다시 보내는 흐름이 있어 보내도 안전하다.
     */
    public boolean isReceiverBankUnderMaintenance(long transferId, Party receiver) {
        String failure;
        try {
            List<Bank> banks = openBankingClient.getBankStatuses();
            if (!banks.isEmpty() && banks.stream().allMatch(Bank::isOpen)) {
                return false;
            }
            Optional<String> userSeqNo =
                    userTokenRepository.findById(receiver.userId()).map(OpenBankingUserToken::getUserSeqNo);
            if (userSeqNo.isEmpty()) {
                failure = "오픈뱅킹 짝이 없음";
            } else {
                Optional<Bank> bank = openBankingClient.getAccounts(userSeqNo.get()).stream()
                        .filter(account -> receiver.fintechUseNum().equals(account.fintechUseNum()))
                        .findFirst()
                        .map(UserInfoResponse.Account::bankCodeStd)
                        .flatMap(bankCode -> find(banks, bankCode));
                if (bank.isPresent()) {
                    return !bank.get().isOpen();
                }
                failure = "계좌나 은행 코드가 목록에 없음";
            }
        } catch (BusinessException e) {
            failure = e.getErrorCode().name();
        } catch (RuntimeException e) {
            // 예외 문장에 응답 내용이 들어갈 수 있어 종류만 남긴다
            failure = e.getClass().getSimpleName();
        }
        log.warn("받는 은행의 점검을 확인하지 못해 그대로 보냄 transferId={} {}", transferId, failure);
        return false;
    }

    private static Optional<Bank> find(List<Bank> banks, String bankCode) {
        return banks.stream().filter(bank -> bankCode != null && bankCode.equals(bank.bankCodeStd())).findFirst();
    }
}
