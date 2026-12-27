package com.br.trade.entity;

/** 송금 상태(내부 값). tb_rmt_t.stts_cd 값 (DB CHECK와 동일). */
public enum TransferStatus {
    /** 저장했고 진행 중. 다음 단계를 보내는 동안도 이 상태다 */
    REQUESTED,
    SUCCEEDED,
    FAILED,
    /** 결과 모름. 실패가 아니라 조회로 확정한다(P2) */
    UNKNOWN,
    /** 반환까지 거절돼 자동으로 다시 보내지 않는다 */
    RETURN_HELD
}
