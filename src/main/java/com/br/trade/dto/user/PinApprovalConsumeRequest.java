package com.br.trade.dto.user;

/** INT-USR-03 PIN 승인 토큰 사용 요청. operationId가 같으면 user가 첫 결과를 그대로 준다. */
public record PinApprovalConsumeRequest(
        String approvalToken,
        long userId,
        Purpose purpose,
        long targetId,
        String operationId
) {

    public enum Purpose {
        /** 갚기. targetId는 회차 번호다 */
        REPAY
    }

    /** 승인 토큰이 로그에 남지 않게 뺀다. */
    @Override
    public String toString() {
        return "PinApprovalConsumeRequest[userId=" + userId + ", purpose=" + purpose + ", targetId=" + targetId + "]";
    }
}
