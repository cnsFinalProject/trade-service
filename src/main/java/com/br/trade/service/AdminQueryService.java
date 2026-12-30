package com.br.trade.service;

import com.br.common.error.BusinessException;
import com.br.trade.dto.admin.AdminTransferResponse;
import com.br.trade.dto.admin.TransferIssueListResponse;
import com.br.trade.dto.admin.TransferIssueListResponse.Item;
import com.br.trade.dto.admin.TransferIssueListResponse.Type;
import com.br.trade.repository.TransferRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 관리자용 조회. 당사자를 따지지 않고 trade DB만 읽는다. */
@Service
@RequiredArgsConstructor
public class AdminQueryService {

    /** 은행 거절 코드는 DB에 없어 고정 문구를 준다. */
    private static final String RETURN_HELD_REASON = "반환이 거절됨";

    private static final String DELAYED_REASON = "30분 넘게 확인 중";

    private final TransferRepository transferRepository;

    /** INT-TR-05 / F-ADM-05. 대여 송금과 갚기를 모두 찾는다. */
    @Transactional(readOnly = true)
    public AdminTransferResponse getTransfer(String requestNo) {
        return transferRepository.findByRequestNo(requestNo).map(AdminTransferResponse::of)
                .orElseThrow(() -> new BusinessException(TradeErrorCode.TRANSFER_NOT_FOUND));
    }

    /** INT-TR-06 / F-ADM-06. since가 null이면 전체를 준다. 두 조회 사이에 상태가 바뀐 송금이 빠지거나 두 번 나오지 않게 한 트랜잭션에서 읽는다. */
    @Transactional(readOnly = true)
    public TransferIssueListResponse getTransferIssues(Instant since) {
        Instant now = Instant.now();
        Instant from = since == null ? Instant.EPOCH : since;
        Stream<Item> held = transferRepository.findHeldReturns(from).stream()
                .map(row -> new Item(Type.RETURN_HELD, row.getTransferId(), row.getRequestNo(), row.getKind(),
                        row.getSince(), elapsedSeconds(row.getSince(), now), RETURN_HELD_REASON));
        Stream<Item> delayed = transferRepository
                .findDelayed(from, now.minus(TransferRecoveryService.DELAYED_AFTER)).stream()
                .map(row -> new Item(Type.DELAYED, row.getTransferId(), row.getRequestNo(), row.getKind(),
                        row.getSince(), elapsedSeconds(row.getSince(), now), DELAYED_REASON));
        return new TransferIssueListResponse(Stream.concat(held, delayed)
                .sorted(Comparator.comparing(Item::since).thenComparing(Item::transferId))
                .toList());
    }

    private static long elapsedSeconds(Instant since, Instant now) {
        // DB와 서버의 시계가 어긋나면 음수가 될 수 있다
        return Math.max(0, Duration.between(since, now).toSeconds());
    }
}
