package com.br.trade.dto.user;

/**
 * INT-USR-01 응답 중 trade가 쓰는 칸만. name은 실명이라 로그에 남기지 않는다.
 * status는 user가 정하는 값이라 enum으로 받지 않는다(모르는 값이 와도 허용 상태가 아니면 거절).
 */
public record UserSummaryResponse(String name, String status) {
}
