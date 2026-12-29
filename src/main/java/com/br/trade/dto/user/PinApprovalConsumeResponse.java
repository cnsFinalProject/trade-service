package com.br.trade.dto.user;

/** INT-USR-03 응답. valid가 Boolean인 이유: 칸이 빠진 응답을 거절(false)로 읽지 않는다. */
public record PinApprovalConsumeResponse(Boolean valid, String reason) {
}
