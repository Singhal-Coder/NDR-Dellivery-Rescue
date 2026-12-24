package com.dellivery.ndr.repository;

import com.dellivery.ndr.domain.Shipment;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ShipmentRepository extends JpaRepository<Shipment, String> {}
