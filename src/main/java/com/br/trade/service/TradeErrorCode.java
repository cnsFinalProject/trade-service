package com.br.trade.service;

import com.br.common.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** trade 전용 오류 코드. 이름과 HTTP 상태는 API 명세 오류 코드 탭을 따른다. */
public enum TradeErrorCode implements ErrorCode {

    TRANSFER_NOT_FOUND(HttpStatus.NOT_FOUND, "송금 기록을 찾을 수 없어요."),
    ROLE_NOT_ALLOWED(HttpStatus.FORBIDDEN, "빌린 사람만 갚을 수 있어요."),
    PIN_APPROVAL_INVALID(HttpStatus.FORBIDDEN, "PIN 확인이 만료됐거나 맞지 않아요. PIN을 다시 입력해 주세요."),
    /** details.transferId에 진행 중인 갚기를 함께 준다. */
    REPAYMENT_IN_PROGRESS(HttpStatus.CONFLICT, "앞서 보낸 갚기의 결과를 확인하고 있어요."),
    INSTALLMENT_NOT_PAYABLE(HttpStatus.CONFLICT, "이미 갚았거나 일정이 바뀐 회차예요."),
    /** details.dueDate에 그 회차의 상환일을 함께 준다. */
    INSTALLMENT_NOT_DUE(HttpStatus.UNPROCESSABLE_CONTENT, "상환일이 되면 갚을 수 있어요."),
    INSUFFICIENT_BALANCE(HttpStatus.UNPROCESSABLE_CONTENT, "주계좌 잔액이 부족해요. 빠져나간 돈은 없어요."),
    DAILY_LIMIT_EXCEEDED(HttpStatus.UNPROCESSABLE_CONTENT, "하루에 보낼 수 있는 1,000만 원을 넘었어요. 빠져나간 돈은 없어요."),
    BANK_MAINTENANCE(HttpStatus.SERVICE_UNAVAILABLE, "은행 점검 중이에요. 빠져나간 돈은 없어요."),
    SAME_ACCOUNT(HttpStatus.UNPROCESSABLE_CONTENT, "보내는 계좌와 받는 계좌가 같아 갚을 수 없어요. 빠져나간 돈은 없어요.");

    private final HttpStatus status;
    private final String message;

    TradeErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }

    @Override
    public HttpStatus status() {
        return status;
    }

    @Override
    public String message() {
        return message;
    }
}
