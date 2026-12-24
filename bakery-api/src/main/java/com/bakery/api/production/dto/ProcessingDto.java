package com.bakery.api.production.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.bakery.api.production.dto.ProductionPoolDto.Ref;

/** 28/BE-5, BE-6: màn Bộ phận Gia công / Đóng gói. */
public final class ProcessingDto {

    private ProcessingDto() {}

    // ── Request ─────────────────────────────────────────────────────────────

    public record ProductionBody(LocalDate productionDate, String note, List<ProdLine> lines) {}

    public record ProdLine(UUID itemId, BigDecimal plannedQty) {}

    public record ReturnBody(List<ReturnLine> lines) {}

    /** {@code heldForRequestId} null = NL chung của bộ phận. */
    public record ReturnLine(UUID itemId, UUID heldForRequestId, BigDecimal qty, String reasonCode, String note) {}

    public record SendBackBody(String note) {}

    // ── Response ────────────────────────────────────────────────────────────

    /** Một dòng tồn của bộ phận: {@code shared} = lô chung, {@code held} = lô giữ cho phiếu SX ({@code requestId}) hoặc phiếu kho ({@code docId}). */
    public record View(Ref warehouse, String kind, Ref source, Ref output, List<StockRow> stock) {}

    public record StockRow(UUID itemId, String name, String unit, BigDecimal shared, List<HeldRow> held) {}

    public record HeldRow(UUID requestId, UUID docId, String code, BigDecimal qty) {}

    /**
     * {@code pendingPick} / {@code pendingApprove} (28/BE-15): số phiếu lấy NL của phiếu này chưa gửi / đã gửi chờ QL duyệt (trong phạm vi
     * mặt hàng của user). Phiếu đóng gói: {@code pendingPick} = 1 khi đang chờ lấy hàng, {@code pendingApprove} = 0.
     */
    public record DocRow(UUID id, String code, String status, Instant createdAt, String createdBy, String createdByName, int lineCount,
                         int pendingPick, int pendingApprove) {}

    /** 28/BE-14: một dòng hàng đầu ra của phiếu gia công. */
    public record ProdLineRow(UUID id, UUID itemId, String code, String name, String unit, BigDecimal plannedQty, BigDecimal producedQty,
                              String lineStatus) {}

    /** 28/BE-14: phiếu gia công + các phiếu lấy NL của nó. {@code allowedActions}: COMPLETE; mỗi phiếu lấy có {@code allowedActions} riêng. */
    public record ProductionDetail(UUID id, String code, String status, LocalDate productionDate, String note, Ref warehouse,
                                   String createdBy, String createdByName, Instant createdAt, List<ProdLineRow> lines,
                                   List<ProductionPoolDto.Doc> picks, List<String> allowedActions) {}

    public record CreatedProduction(UUID id, String code, List<ProductionPoolDto.CreatedPick> picks) {}

    public record CreatedReturn(UUID id, String code) {}
}
