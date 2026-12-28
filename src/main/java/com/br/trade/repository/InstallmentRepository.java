package com.br.trade.repository;

import com.br.trade.entity.Installment;
import com.br.trade.entity.InstallmentStatus;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InstallmentRepository extends JpaRepository<Installment, Long> {

    List<Installment> findByContractIdAndStatusInOrderByInstallmentNo(
            Long contractId, Collection<InstallmentStatus> statuses);
}
