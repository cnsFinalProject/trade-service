package com.br.trade.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.trade.entity.OpenBankingTokenStatus;
import com.br.trade.entity.OpenBankingUserToken;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

// validate: 엔티티의 칸 이름 · 타입이 Flyway 표와 다르면 켜지지 않는다
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
class OpenBankingUserTokenRepositoryTest {

    private static final String ACTOR = "MBR:1";

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    OpenBankingUserTokenRepository repository;

    @Test
    void 짝을_넣으면_LINKED로_저장된다() {
        assertThat(repository.insertIfAbsent(1L, "1100000001", ACTOR)).isEqualTo(1);

        OpenBankingUserToken saved = repository.findById(1L).orElseThrow();
        assertThat(saved.getUserSeqNo()).isEqualTo("1100000001");
        assertThat(saved.getStatus()).isEqualTo(OpenBankingTokenStatus.LINKED);
        assertThat(saved.getCreatedAt()).isNotNull();
        assertThat(saved.getCreatedBy()).isEqualTo(ACTOR);
        assertThat(saved.getUpdatedBy()).isEqualTo(ACTOR);
    }

    @Test
    void 같은_회원을_다시_넣으면_0이고_처음_짝이_그대로다() {
        repository.insertIfAbsent(1L, "1100000001", ACTOR);

        assertThat(repository.insertIfAbsent(1L, "1100000002", ACTOR)).isZero();
        assertThat(repository.findById(1L).orElseThrow().getUserSeqNo()).isEqualTo("1100000001");
    }

    @Test
    void 다른_회원과_묶인_사용자_번호는_0이고_저장되지_않는다() {
        repository.insertIfAbsent(1L, "1100000001", ACTOR);

        assertThat(repository.insertIfAbsent(2L, "1100000001", ACTOR)).isZero();
        assertThat(repository.findById(2L)).isEmpty();
    }
}
