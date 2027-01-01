package com.br.trade.service;

import com.br.trade.client.OpenBankingClient;
import com.br.trade.client.UserClient;
import com.br.trade.dto.transfer.TransferBlockReason;
import com.br.trade.dto.transfer.TransferPrecheckResponse;
import com.br.trade.dto.user.TransferAccountResponse;
import com.br.trade.repository.TransferStepRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.Supplier;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * INT-TR-07 / F-TR-02 · F-TR-19 · F-TR-25 대여 송금 전 확인. 갚기(API-TR-04)도 쓴다.
 * 하루 한도 → 은행 점검 → 잔액 순서로 보고, 앞에서 막히면 뒤는 부르지 않는다.
 * 미리 막는 용도라 아무것도 저장하지 않고, 최종 한도 검사는 출금할 때 오픈뱅킹이 한다.
 * user · 오픈뱅킹 호출이 DB 트랜잭션 안에 들어가지 않게 @Transactional을 걸지 않는다.
 * 이름 · 핀테크이용번호 · 잔액은 로그에 남기지 않는다.
 */
@Slf4j
@Service
public class TransferPrecheckService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final TransferStepRepository stepRepository;
    private final UserClient userClient;
    private final BankStatusService bankStatusService;
    private final OpenBankingClient openBankingClient;
    private final BankTranIdGenerator bankTranIdGenerator;
    private final long withdrawDailyLimit;

    public TransferPrecheckService(TransferStepRepository stepRepository, UserClient userClient,
                                   BankStatusService bankStatusService, OpenBankingClient openBankingClient,
                                   BankTranIdGenerator bankTranIdGenerator,
                                   @Value("${br.transfer.withdraw-daily-limit}") long withdrawDailyLimit) {
        this.stepRepository = stepRepository;
        this.userClient = userClient;
        this.bankStatusService = bankStatusService;
        this.openBankingClient = openBankingClient;
        this.bankTranIdGenerator = bankTranIdGenerator;
        this.withdrawDailyLimit = withdrawDailyLimit;
    }

    public TransferPrecheckResponse precheck(long userId, long amount) {
        return precheck(userId, amount, () -> userClient.getTransferAccount(userId));
    }

    /** 한도에서 막히면 account를 부르지 않는다. otherBankCodes는 보내는 사람 은행과 함께 점검을 볼 은행이다. */
    public TransferPrecheckResponse precheck(long userId, long amount, Supplier<TransferAccountResponse> account,
                                             String... otherBankCodes) {
        // 남은 한도를 묻는 API가 없어 trade 기록으로 센다
        Instant today = LocalDate.now(KST).atStartOfDay(KST).toInstant();
        // 더하지 않고 빼서 비교한다. 아주 큰 금액을 더하면 넘쳐서 음수가 될 수 있다
        if (amount > withdrawDailyLimit - stepRepository.sumWithdrawalsSince(userId, today)) {
            return blocked(userId, TransferBlockReason.DAILY_LIMIT_EXCEEDED);
        }

        TransferAccountResponse sender = account.get();
        List<String> bankCodes = Stream.concat(Stream.of(sender.bankCode()), Stream.of(otherBankCodes)).toList();
        if (bankStatusService.isAnyUnderMaintenance(bankCodes)) {
            return blocked(userId, TransferBlockReason.BANK_MAINTENANCE);
        }
        OptionalLong available =
                openBankingClient.getAvailableAmount(bankTranIdGenerator.next(), sender.fintechUseNum());
        // 은행 상태를 본 뒤에 점검이 시작될 수 있다
        if (available.isEmpty()) {
            return blocked(userId, TransferBlockReason.BANK_MAINTENANCE);
        }
        if (available.getAsLong() < amount) {
            return blocked(userId, TransferBlockReason.INSUFFICIENT_BALANCE);
        }
        return new TransferPrecheckResponse(true, null);
    }

    private static TransferPrecheckResponse blocked(long userId, TransferBlockReason reason) {
        log.info("송금 전 확인에서 막힘 userId={} reason={}", userId, reason);
        return new TransferPrecheckResponse(false, reason);
    }
}
