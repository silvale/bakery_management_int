package com.bakery.api.inventory.entity;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** 28: lịch sử Admin sửa phiếu nhập đã khóa; {@code changes} = [{lineId, field, old, new}]. */
@Getter
@Setter
@Entity
@Table(name = "inventory_request_edit")
public class InventoryRequestEdit {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "request_id", nullable = false)
    private UUID requestId;

    @Column(name = "reason_code", nullable = false, length = 50)
    private String reasonCode;

    @Column(name = "note", length = 500)
    private String note;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "changes", nullable = false, columnDefinition = "jsonb")
    private List<Map<String, Object>> changes;

    @Column(name = "edited_by", length = 100)
    private String editedBy;

    @Column(name = "edited_at", nullable = false)
    private Instant editedAt = Instant.now();
}
