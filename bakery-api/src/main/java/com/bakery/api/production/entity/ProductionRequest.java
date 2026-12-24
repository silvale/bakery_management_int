package com.bakery.api.production.entity;

import org.hibernate.envers.Audited;
import org.hibernate.envers.NotAudited;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import com.bakery.framework.entity.BaseEntity;
import com.bakery.framework.entity.ProductionType;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * Phiếu yêu cầu sản xuất bánh.
 *
 * <p>DAILY: tạo từ ProductionPlan đã APPROVED (hoặc thủ công từ manager).
 * <p>ORDER: tạo thủ công khi có đơn đặt hàng phát sinh trong ngày.
 *
 * <p>Lifecycle: DRAFT → APPROVED (trừ NL kho bếp) → IN_PROGRESS → DONE (tất cả lines COMPLETED)
 */
@Getter
@Setter
@Audited
@Entity
@Table(name = "production_request")
public class ProductionRequest extends BaseEntity {

    /** Mã phiếu tự sinh, e.g., PR-DAILY-20260708-001 hoặc PR-ORDER-20260708-001 */
    @Column(name = "code", unique = true, length = 50)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(name = "production_type", nullable = false, length = 20)
    private ProductionType productionType;

    @Column(name = "production_date", nullable = false)
    private LocalDate productionDate;

    @Column(name = "note", length = 500)
    private String note;

    /** 28: phiếu gia công của Bộ phận Gia công (null = phiếu SX của bếp, dùng kho bảng tạm như 24). */
    @org.hibernate.envers.Audited(targetAuditMode = org.hibernate.envers.RelationTargetAuditMode.NOT_AUDITED)
    @jakarta.persistence.ManyToOne(fetch = jakarta.persistence.FetchType.LAZY)
    @jakarta.persistence.JoinColumn(name = "processing_warehouse_id")
    private com.bakery.api.master.entity.Warehouse processingWarehouse;

    /** 20/D7: bếp trưởng xác nhận đóng phiếu SEMI (mọi dòng xong, bảng tạm về 0). */
    @NotAudited
    @Column(name = "closed_at")
    private java.time.Instant closedAt;

    @NotAudited
    @Column(name = "closed_by", length = 100)
    private String closedBy;

    @NotAudited
    @OneToMany(mappedBy = "productionRequest", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("sortOrder ASC")
    private List<ProductionRequestLine> lines = new ArrayList<>();
}
