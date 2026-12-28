package com.br.trade.service;

import com.br.trade.dto.admin.TransferIssueListResponse;
import com.br.trade.dto.admin.TransferIssueListResponse.Item;
import com.br.trade.dto.admin.TransferIssueListResponse.Type;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferRepository.HeldReturn;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** INT-TR-06 / F-ADM-06 관리자용 처리 이상 건 조회. */
@Service
@RequiredArgsConstructor
public class AdminQueryService {

    /** 은행 거절 코드는 DB에 없어 고정 문구를 준다. */
    private static final String RETURN_HELD_REASON = "반환이 거절됨";

    private final TransferRepository transferRepository;

    /** since가 null이면 전체를 준다. */
    public TransferIssueListResponse getTransferIssues(Instant since) {
        Instant now = Instant.now();
        return new TransferIssueListResponse(
                transferRepository.findHeldReturns(since == null ? Instant.EPOCH : since).stream()
                        .map(held -> toItem(held, now))
                        .toList());
    }

    private static Item toItem(HeldReturn held, Instant now) {
        // DB와 서버의 시계가 어긋나면 음수가 될 수 있다
        long elapsedSeconds = Math.max(0, Duration.between(held.getSince(), now).toSeconds());
        return new Item(Type.RETURN_HELD, held.getTransferId(), held.getRequestNo(), held.getKind(),
                held.getSince(), elapsedSeconds, RETURN_HELD_REASON);
    }
}
