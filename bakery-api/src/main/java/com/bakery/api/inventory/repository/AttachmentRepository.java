package com.bakery.api.inventory.repository;

import java.util.List;
import java.util.UUID;

import com.bakery.api.inventory.entity.Attachment;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AttachmentRepository extends JpaRepository<Attachment, UUID> {
    /** idx_attachment_owner (owner_id, kind). */
    List<Attachment> findByOwnerIdOrderByCreatedAtAsc(UUID ownerId);
    long countByOwnerIdAndKind(UUID ownerId, String kind);
}
