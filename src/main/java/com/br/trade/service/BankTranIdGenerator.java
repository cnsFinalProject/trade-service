package com.br.trade.service;

import com.br.trade.config.OpenBankingProperties;
import java.util.Locale;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 은행거래고유번호(bank_tran_id) 20자 = 이용기관코드 10자 + "U" + 일련번호 9자리.
 * 일련번호는 DB 시퀀스에서 받아 서버가 여러 대여도 겹치지 않는다(P3: 같은 번호로 다시 보내면 같은 거래로 본다).
 */
@Component
public class BankTranIdGenerator {

    private static final String NEXT_SERIAL_SQL = "SELECT NEXTVAL(sq_bank_dlng_id)";
    private static final long MAX_SERIAL = 999_999_999L;
    /** MariaDB ER_SEQUENCE_RUN_OUT. V5의 시퀀스는 9자리를 다 쓰면 1로 돌아가지 않고 이 오류를 낸다. */
    private static final int SEQUENCE_RUN_OUT = 4084;

    private final JdbcClient jdbcClient;
    private final String orgCode;

    public BankTranIdGenerator(JdbcClient jdbcClient, OpenBankingProperties properties) {
        this.jdbcClient = jdbcClient;
        this.orgCode = properties.orgCode();
    }

    public String next() {
        long serial;
        try {
            serial = jdbcClient.sql(NEXT_SERIAL_SQL).query(Long.class).single();
        } catch (UncategorizedSQLException e) {
            if (e.getSQLException().getErrorCode() == SEQUENCE_RUN_OUT) {
                throw new IllegalStateException("bank_tran_id 일련번호 9자리를 다 썼습니다.", e);
            }
            throw e;
        }
        // 9자리를 넘으면 잘라 쓰지 않고 멈춘다. 잘라 쓰면 예전 번호와 겹친다
        if (serial < 1 || serial > MAX_SERIAL) {
            throw new IllegalStateException("bank_tran_id 일련번호가 9자리 범위를 벗어났습니다: " + serial);
        }
        // 서버 언어 설정(예: 아랍어)에 따라 다른 숫자 글자가 나오지 않게 고정한다
        return orgCode + "U" + String.format(Locale.ROOT, "%09d", serial);
    }
}
