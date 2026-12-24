package com.bakery.api.inventory.repository;

import java.util.List;
import java.util.UUID;

import com.bakery.api.inventory.entity.InventoryRequestEdit;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InventoryRequestEditRepository extends JpaRepository<InventoryRequestEdit, UUID> {
    /** idx_inv_req_edit_request. */
    List<InventoryRequestEdit> findByRequestIdOrderByEditedAtDesc(UUID requestId);
}
