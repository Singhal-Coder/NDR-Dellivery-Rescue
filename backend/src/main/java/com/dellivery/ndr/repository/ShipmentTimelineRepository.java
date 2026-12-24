package com.dellivery.ndr.repository;

import com.dellivery.ndr.domain.ShipmentTimeline;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ShipmentTimelineRepository extends JpaRepository<ShipmentTimeline, Long> {

    List<ShipmentTimeline> findByAwbOrderByCreatedAtAscIdAsc(String awb);
}
