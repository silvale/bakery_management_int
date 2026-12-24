package com.bakery.api.production.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.bakery.framework.entity.ProductionLineStatus;
import org.junit.jupiter.api.Test;

class ProcessingServiceTest {

    private static final Set<String> REASONS = Set.of("LEFTOVER", "EXCHANGE", "DAMAGED", "OTHER");

    @Test
    void productionLineBlocker() {
        assertThat(ProcessingService.productionLineBlocker("X", true, true, new BigDecimal("10"))).isNull();
        assertThat(ProcessingService.productionLineBlocker("X", false, true, BigDecimal.TEN)).contains("không phải hàng gia công");
        assertThat(ProcessingService.productionLineBlocker("X", true, false, BigDecimal.TEN)).contains("chưa có công thức");
        assertThat(ProcessingService.productionLineBlocker("X", true, true, BigDecimal.ZERO)).contains("lớn hơn 0");
        assertThat(ProcessingService.productionLineBlocker("X", true, true, null)).contains("lớn hơn 0");
    }

    @Test
    void returnLineBlocker() {
        assertThat(ProcessingService.returnLineBlocker("Bột", BigDecimal.ONE, "LEFTOVER", null, REASONS)).isNull();
        assertThat(ProcessingService.returnLineBlocker("Bột", BigDecimal.ONE, null, null, REASONS)).contains("lý do");
        assertThat(ProcessingService.returnLineBlocker("Bột", BigDecimal.ONE, "ZZZ", null, REASONS)).contains("không hợp lệ");
        assertThat(ProcessingService.returnLineBlocker("Bột", BigDecimal.ONE, "OTHER", " ", REASONS)).contains("cần ghi chú");
        assertThat(ProcessingService.returnLineBlocker("Bột", BigDecimal.ONE, "OTHER", "vỡ bao", REASONS)).isNull();
        assertThat(ProcessingService.returnLineBlocker("Bột", BigDecimal.ZERO, "LEFTOVER", null, REASONS)).contains("lớn hơn 0");
    }

    @Test
    void visibleOnlyForOwnItems() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        assertThat(ProcessingService.visible(false, Set.of(a), Set.of())).isTrue();
        assertThat(ProcessingService.visible(true, Set.of(a, b), Set.of(b))).isTrue();
        assertThat(ProcessingService.visible(true, Set.of(a), Set.of(b))).isFalse();
    }

    @Test
    void productionStatus() {
        assertThat(ProcessingService.productionStatus(List.of(ProductionLineStatus.COMPLETED, ProductionLineStatus.COMPLETED))).isEqualTo("COMPLETED");
        assertThat(ProcessingService.productionStatus(List.of(ProductionLineStatus.COMPLETED, ProductionLineStatus.PENDING))).isEqualTo("OPEN");
        assertThat(ProcessingService.productionStatus(List.of())).isEqualTo("OPEN");
    }

    @Test
    void repackLineBlocker() {
        BigDecimal ten = new BigDecimal("10");
        assertThat(RepackService.lineBlocker("Bột", true, false, BigDecimal.ONE, ten)).isNull();
        assertThat(RepackService.lineBlocker("Bột", false, false, BigDecimal.ONE, ten)).contains("quy cách nguồn");
        assertThat(RepackService.lineBlocker("Bột", true, true, BigDecimal.ONE, ten)).contains("trùng quy cách đích");
        assertThat(RepackService.lineBlocker("Bột", true, false, BigDecimal.ZERO, ten)).contains("lớn hơn 0");
        assertThat(RepackService.lineBlocker("Bột", true, false, BigDecimal.ONE, BigDecimal.ZERO)).contains("quá ít");
    }

    @Test
    void phieuLayChoLayHayChoDuyet() {   // 28/BE-14, BE-15
        assertThat(ProcessingService.waitingOf(true, false)).isEqualTo("PICK");
        assertThat(ProcessingService.waitingOf(true, true)).isEqualTo("APPROVE");
        assertThat(ProcessingService.waitingOf(false, true)).isNull();   // đã xác nhận / từ chối
        assertThat(ProcessingService.waitingMatches(null, 0, 0)).isTrue();
        assertThat(ProcessingService.waitingMatches("PICK", 1, 0)).isTrue();
        assertThat(ProcessingService.waitingMatches("PICK", 0, 2)).isFalse();
        assertThat(ProcessingService.waitingMatches("APPROVE", 0, 2)).isTrue();
    }

    @Test
    void nutCuaPhieuLay() {
        // NV Xử lý (PICK): gửi khi chưa gửi; không gửi thay phần của người khác
        assertThat(ProcessingService.pickActions(true, false, true, false, true)).containsExactly("SUBMIT");
        assertThat(ProcessingService.pickActions(true, false, true, false, false)).isEmpty();
        assertThat(ProcessingService.pickActions(true, true, true, false, true)).isEmpty();   // đã gửi, không có quyền duyệt
        // QL (APPROVE_PICK): chỉ khi đã gửi
        assertThat(ProcessingService.pickActions(true, true, false, true, true)).containsExactly("APPROVE", "SEND_BACK");
        assertThat(ProcessingService.pickActions(true, false, false, true, true)).isEmpty();
        // đã xác nhận / từ chối: không còn nút
        assertThat(ProcessingService.pickActions(false, true, true, true, true)).isEmpty();
    }

    @Test
    void ghiChuTraLaiGanNhat() {
        assertThat(ProcessingService.lastSendBack(null)).isNull();
        assertThat(ProcessingService.lastSendBack("Lấy cho mẻ sáng")).isNull();
        assertThat(ProcessingService.lastSendBack("x | QL trả lại: thiếu bột")).isEqualTo("thiếu bột");
        assertThat(ProcessingService.lastSendBack("QL trả lại: lần 1 | QL trả lại: lần 2")).isEqualTo("lần 2");
    }
}
