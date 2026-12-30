package com.br.trade.repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 오늘 이미 한 일을 아웃박스와 shedlock에서 읽는다. 두 표의 시각은 UTC라 JVM 시간대를 타지 않게 LocalDateTime으로 비교한다. */
@Repository
@RequiredArgsConstructor
public class SignalHistoryRepository {

    private final JdbcClient jdbcClient;

    /** since부터 저장한 상환일 신호(DUE_ALERT)의 회차 번호. */
    public Set<Long> findDueAlertedInstallmentIds(Instant since) {
        return jdbcClient.sql("""
                select cast(json_value(telgm_cn, '$.installmentId') as signed)
                  from tb_otbx_evt_t
                 where evt_type_cd = 'signal'
                   and crt_dt >= ?
                   and json_value(telgm_cn, '$.type') = 'DUE_ALERT'
                """).param(utc(since)).query(Long.class).set();
    }

    /** 이 이름의 예약 작업이 since부터 한 번이라도 돌았는지. 잠금을 잡으면 시각이 바뀌므로 잡기 전에 부른다. */
    public boolean hasRunSince(String lockName, Instant since) {
        return jdbcClient.sql("select count(*) from shedlock where name = ? and locked_at >= ?")
                .param(lockName).param(utc(since)).query(Long.class).single() > 0;
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
