package com.br.trade.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.client.UserClient;
import com.br.trade.dto.assistant.RepaymentOutlookResponse;
import com.br.trade.dto.assistant.TransactionListResponse;
import com.br.trade.dto.openbanking.AccountTransactionListResponse;
import com.br.trade.entity.Installment;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferStepRepository;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 상환 일정 도우미(ai)가 읽는 값. 거래내역과 잔액은 저장하지 않고 그때그때 오픈뱅킹에 묻는다.
 * user · 오픈뱅킹 호출이 DB 트랜잭션 안에 들어가지 않게 @Transactional을 걸지 않는다.
 * 핀테크이용번호 · 거래내역 · 잔액은 로그에 남기지 않는다.
 */
@Service
@RequiredArgsConstructor
public class AssistantQueryService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final InstallmentRepository installmentRepository;
    private final TransferStepRepository stepRepository;
    private final UserClient userClient;
    private final OpenBankingClient openBankingClient;
    private final BankTranIdGenerator bankTranIdGenerator;

    /** INT-TR-03. 우리가 보낸 이체는 송금 단계에 거래번호가 있다. */
    public TransactionListResponse getTransactions(long userId, LocalDate from, LocalDate to, String cursor) {
        AccountTransactionListResponse page = openBankingClient.getTransactions(
                bankTranIdGenerator.next(), userClient.getTransferAccount(userId).fintechUseNum(), from, to, cursor);
        Set<String> ours = stepRepository.findExistingBankTranIds(
                page.resList().stream().map(AccountTransactionListResponse.Item::bankTranId).toList());
        return new TransactionListResponse(
                page.resList().stream()
                        .map(row -> new TransactionListResponse.Item(row.tranDate(), row.tranAmt(),
                                "입금".equals(row.inoutType()) ? "IN" : "OUT", ours.contains(row.bankTranId())))
                        .toList(),
                "Y".equals(page.nextPageYn()) ? page.beforInquiryTraceInfo() : null);
    }

    /**
     * INT-TR-04. 밀린 회차와 오늘부터 days일 안에 갚을 회차를 계약마다 하나로 줄인다. 잔액을 못 읽으면 503이다.
     * TODO(결정필요): days의 뜻과 계약당 한 줄은 명세에 없어 이렇게 읽었다.
     */
    public RepaymentOutlookResponse getRepaymentOutlook(long userId, int days) {
        LocalDate today = LocalDate.now(KST);
        Map<Long, RepaymentOutlookResponse.Item> earliest = new LinkedHashMap<>();
        for (Installment row : installmentRepository.findUnpaidByBorrower(userId, today.plusDays(days))) {
            earliest.putIfAbsent(row.getContractId(), new RepaymentOutlookResponse.Item(
                    row.getContractId(), row.getDueDate(), row.getAmount(),
                    Math.max(0, ChronoUnit.DAYS.between(row.getDueDate(), today))));
        }
        long balance = openBankingClient.getAvailableAmount(
                        bankTranIdGenerator.next(), userClient.getTransferAccount(userId).fintechUseNum())
                .orElseThrow(() -> new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE));
        return new RepaymentOutlookResponse(earliest.values().stream().toList(), balance);
    }
}
