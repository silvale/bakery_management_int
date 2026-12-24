package com.bakery.api.production.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.bakery.api.production.dto.ProductionPoolDto.Ref;

/** 28/BE-6: phiếu đóng gói. */
public final class RepackDto {

    private RepackDto() {}

    public record CreateBody(String note, List<CreateLine> lines) {}

    public record CreateLine(UUID itemId, UUID sourcePackagingId, BigDecimal sourcePacks) {}

    public record PickBody(List<PickLine> lines) {}

    public record PickLine(UUID lineId, BigDecimal sourcePacks) {}

    public record CompleteBody(List<ActualLine> lines) {}

    public record ActualLine(UUID lineId, BigDecimal actualPacks) {}

    public record Pack(UUID id, String name, BigDecimal qtyPerPack) {}

    /**
     * {@code sourcePacks} = số bao nguồn kế hoạch; {@code pickedPacks} null tới khi lấy hàng. {@code takenQty}/{@code madeQty}/
     * {@code lossQty} tính theo đơn vị gốc, chỉ có sau khi lấy / hoàn thành. {@code lossAmount} null khi user không xem được giá vốn.
     */
    public record Line(UUID id, Ref item, String unit, Pack sourcePackaging, BigDecimal sourcePacks, BigDecimal pickedPacks,
                       Pack targetPackaging, BigDecimal plannedPacks, BigDecimal actualPacks,
                       BigDecimal takenQty, BigDecimal madeQty, BigDecimal lossQty, BigDecimal lossAmount) {}

    public record Doc(UUID id, String code, String status, String statusLabel, LocalDate requestDate, Instant createdAt,
                      String createdBy, String createdByName, String note, Ref warehouse, List<Line> lines, List<String> allowedActions,
                      BigDecimal totalLossAmount) {}
}
