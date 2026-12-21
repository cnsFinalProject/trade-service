package com.br.trade.service;

import com.br.trade.config.OpenBankingProperties;
import java.util.Locale;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 은행거래고유번호(bank_tran_id) 20자 = 이용기관코드 10자 + "U" + 일련번호 9자리.
 * 일련번호는 DB 시퀀스에서 받아 서버가 여러 대여도 겹치지 않는다(P3: 같은 번호로 다시 보내면 같은 거래로 본다).
 * 시퀀스를 만드는 trade Flyway V5는 DB 담당이 만든다. 머지 전에는 실제 DB에서 이 메서드가 실패한다(아직 부르는 곳 없음).
 */
@Component
public class BankTranIdGenerator {

    // TODO(결정필요): 시퀀스 이름 sq_bank_dlng_id는 가안. V5에서 정해지는 이름으로 맞춘다
    private static final String NEXT_SERIAL_SQL = "SELECT NEXTVAL(sq_bank_dlng_id)";
    private static final long MAX_SERIAL = 999_999_999L;

    private final JdbcClient jdbcClient;
    private final String orgCode;

    public BankTranIdGenerator(JdbcClient jdbcClient, OpenBankingProperties properties) {
        this.jdbcClient = jdbcClient;
        this.orgCode = properties.orgCode();
    }

    public String next() {
        long serial = jdbcClient.sql(NEXT_SERIAL_SQL).query(Long.class).single();
        // 9자리를 넘으면 잘라 쓰지 않고 멈춘다. 잘라 쓰면 예전 번호와 겹친다
        if (serial < 1 || serial > MAX_SERIAL) {
            throw new IllegalStateException("bank_tran_id 일련번호가 9자리 범위를 벗어났습니다: " + serial);
        }
        // 서버 언어 설정(예: 아랍어)에 따라 다른 숫자 글자가 나오지 않게 고정한다
        return orgCode + "U" + String.format(Locale.ROOT, "%09d", serial);
    }
}
