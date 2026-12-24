package com.dellivery.ndr.repository;

import com.dellivery.ndr.domain.TmsWriteJob;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TmsWriteJobRepository extends JpaRepository<TmsWriteJob, Long> {

    Optional<TmsWriteJob> findByIdempotencyKey(String idempotencyKey);
}
