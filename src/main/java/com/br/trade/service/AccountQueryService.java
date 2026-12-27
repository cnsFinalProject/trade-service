package com.br.trade.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.persistence.Auditor;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.client.UserClient;
import com.br.trade.dto.openbanking.BankAccountListResponse;
import com.br.trade.dto.openbanking.UserInfoResponse;
import com.br.trade.dto.user.UserSummaryResponse;
import com.br.trade.entity.OpenBankingUserToken;
import com.br.trade.repository.OpenBankingUserTokenRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * INT-TR-01 / F-USR-08-1 · F-TR-16 등록 계좌 목록.
 * 목록은 판단 없이 전달만 한다(실명 대조 · 지금 주계좌 빼기는 user).
 * user · 오픈뱅킹 호출은 DB 트랜잭션 밖에서 한다.
 * 실명 · 계좌번호 · 핀테크이용번호 · 사용자 번호(user_seq_no)는 로그에 남기지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountQueryService {

    private static final Set<String> ALLOWED_STATUSES = Set.of("PENDING", "ACTIVE");
    /** MariaDB ER_LOCK_DEADLOCK */
    private static final int DEADLOCK = 1213;

    private final OpenBankingUserTokenRepository userTokenRepository;
    private final UserClient userClient;
    private final OpenBankingClient openBankingClient;
    private final TransactionTemplate transactionTemplate;

    public BankAccountListResponse getAccounts(long userId) {
        UserSummaryResponse user = userClient.getSummary(userId);
        if (user.status() == null || !ALLOWED_STATUSES.contains(user.status())) {
            throw new BusinessException(CommonErrorCode.INVALID_STATE,
                    user.status() == null ? Map.of() : Map.of("status", user.status()));
        }

        Optional<String> userSeqNo = findLinked(userId);
        if (userSeqNo.isPresent()) {
            log.info("오픈뱅킹 짝 있음 userId={}", userId);
        } else {
            userSeqNo = link(userId, user.name());
        }

        List<BankAccountListResponse.Item> items = userSeqNo
                .map(openBankingClient::getAccounts)
                .orElse(List.of())
                .stream()
                .map(AccountQueryService::toItem)
                .toList();
        log.info("등록 계좌 조회 userId={} 계좌 {}개", userId, items.size());
        return new BankAccountListResponse(items);
    }

    /**
     * 모의 전용: 실명으로 오픈뱅킹 사용자를 찾아 짝을 만든다. 못 찾으면 만들지 않는다.
     * 지금은 MOCK으로만 켜진다(TESTBED는 OpenBankingProperties가 시작할 때 막는다).
     * TODO(P6~P7): 테스트베드는 금결원이 짝을 정하므로(API-TR-12) 여기를 타지 않게 한다
     */
    private Optional<String> link(long userId, String name) {
        Optional<String> found = openBankingClient.findUserSeqNo(name);
        if (found.isEmpty()) {
            log.info("오픈뱅킹 짝 못 찾음 userId={}", userId);
            return Optional.empty();
        }

        int inserted = saveLink(userId, found.get());
        // 처음 두 요청이 겹치면 늦은 쪽은 0줄이다. 어느 쪽이든 저장된 짝을 다시 읽어 쓴다
        Optional<String> linked = findLinked(userId);
        if (linked.isEmpty()) {
            // TODO(결정필요): 탈퇴 · 만료 뒤 다시 가입해 같은 사람의 회원 번호가 바뀌면 옛 짝을 어떻게 할지. 정하기 전에는 옮기지 않고 빈 목록
            log.warn("오픈뱅킹 사용자가 이미 다른 회원과 묶여 있어 짝을 만들지 못함 userId={}", userId);
        } else {
            log.info("오픈뱅킹 짝 {} userId={}", inserted == 1 ? "새로 만듦" : "있음", userId);
        }
        return linked;
    }

    /** 짝 저장이 겹쳐 교착이 나면 새 트랜잭션에서 한 번만 다시 저장한다. user · 오픈뱅킹은 다시 부르지 않는다. */
    private int saveLink(long userId, String userSeqNo) {
        try {
            return insertLink(userId, userSeqNo);
        } catch (CannotAcquireLockException e) {
            if (!isDeadlock(e)) {
                throw e;
            }
            log.warn("오픈뱅킹 짝 저장이 겹쳐 교착이 남. 한 번 다시 저장함 userId={}", userId);
            return insertLink(userId, userSeqNo);
        }
    }

    private int insertLink(long userId, String userSeqNo) {
        return transactionTemplate.execute(
                status -> userTokenRepository.insertIfAbsent(userId, userSeqNo, Auditor.current()));
    }

    /** 잠금 대기 시간 초과(1205)도 같은 스프링 예외로 와서 DB 오류 번호로 가른다. */
    private static boolean isDeadlock(CannotAcquireLockException e) {
        return e.getRootCause() instanceof SQLException cause && cause.getErrorCode() == DEADLOCK;
    }

    private Optional<String> findLinked(long userId) {
        return userTokenRepository.findById(userId).map(OpenBankingUserToken::getUserSeqNo);
    }

    private static BankAccountListResponse.Item toItem(UserInfoResponse.Account account) {
        return new BankAccountListResponse.Item(
                accountRef(account.fintechUseNum()),
                account.bankCodeStd(),
                account.bankName(),
                account.bankName() + " 입출금",
                account.accountNumMasked(),
                account.accountHolderName(),
                account.fintechUseNum());
    }

    /** 가안, user와 맞춤: "acc_" + SHA-256(핀테크이용번호) 16진수 앞 20자리. 같은 계좌면 늘 같은 값이다. */
    static String accountRef(String fintechUseNum) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(fintechUseNum.getBytes(StandardCharsets.UTF_8));
            return "acc_" + HexFormat.of().formatHex(hash).substring(0, 20);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // SHA-256은 모든 JVM에 있다
        }
    }
}
