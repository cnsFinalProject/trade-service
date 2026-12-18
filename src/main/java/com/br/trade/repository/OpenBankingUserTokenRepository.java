package com.br.trade.repository;

import com.br.trade.entity.OpenBankingUserToken;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OpenBankingUserTokenRepository extends JpaRepository<OpenBankingUserToken, Long> {

    Optional<OpenBankingUserToken> findByOpenBankingUserNo(String openBankingUserNo);
}
