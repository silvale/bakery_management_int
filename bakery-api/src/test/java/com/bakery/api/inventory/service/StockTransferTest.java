package com.bakery.api.inventory.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.bakery.api.inventory.entity.StockLot;
import com.bakery.api.master.entity.ItemPackaging;
import org.junit.jupiter.api.Test;

/** 24/BE-1: RETURN chỉ trừ đúng nhóm lô (§4.3); TRANSFER (nhóm null) không đổi hành vi. */
class StockTransferTest {

    private static StockLot lot(UUID reserved) {
        StockLot l = new StockLot();
        l.setQtyRemaining(BigDecimal.ONE);
        l.setReservedForRequestId(reserved);
        return l;
    }

    @Test void commonGroupSkipsLotsHeldForAnyRequest() {
        UUID pr = UUID.randomUUID();
        StockLot common = lot(null), held = lot(pr);
        assertThat(StockTransfer.eligible(List.of(held, common), null)).containsExactly(common);
    }

    @Test void heldGroupTakesOnlyThatRequestsLots() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        StockLot la = lot(a), lb = lot(b), common = lot(null);
        assertThat(StockTransfer.eligible(List.of(la, lb, common), a)).containsExactly(la);
    }

    // ── 28/BE-2: quy cách theo lô ────────────────────────────────────────────

    private static ItemPackaging pack(String name, String qty) {
        ItemPackaging p = new ItemPackaging();
        p.setId(UUID.randomUUID());
        p.setQtyPerPack(new BigDecimal(qty));
        com.bakery.api.master.entity.Unit u = new com.bakery.api.master.entity.Unit();
        u.setName(name);
        p.setUnit(u);
        return p;
    }

    private static StockLot lotOf(ItemPackaging p) {
        StockLot l = lot(null);
        l.setPackaging(p);
        return l;
    }

    @Test void filterKeepsOnlyLotsOfThatPackaging() {
        ItemPackaging bao100 = pack("Bao", "100"), bao10 = pack("Bao", "10");
        StockLot a = lotOf(bao100), b = lotOf(bao10), loose = lotOf(null);
        assertThat(StockTransfer.eligible(List.of(a, b, loose), null, PackFilter.of(bao100))).containsExactly(a);
        assertThat(StockTransfer.eligible(List.of(a, b, loose), null, PackFilter.LOOSE)).containsExactly(loose);
        assertThat(StockTransfer.eligible(List.of(a, b, loose), null, null)).containsExactly(a, b, loose);   // không lọc = như cũ
    }

    @Test void packsAndLabelsAndShortMessage() {
        ItemPackaging bao100 = pack("Bao", "100");
        assertThat(PackFilter.packsOf(new BigDecimal("250"), bao100.getQtyPerPack())).isEqualByComparingTo("2.5");
        assertThat(PackFilter.label(bao100, "KG")).isEqualTo("Bao 100kg");
        assertThat(PackFilter.shortMessage("Bột", bao100, "KG", new BigDecimal("200"))).isEqualTo("Bột: chỉ còn 2 Bao 100kg");
        assertThat(PackFilter.shortMessage("Bột", null, "KG", new BigDecimal("3.50"))).isEqualTo("Bột: chỉ còn 3.5 kg lẻ");
    }

    @Test void khoTongLineMustChoosePackagingOrLoose() {
        ItemPackaging bao = pack("Bao", "10");
        assertThat(PackFilter.lineBlocker("Bột", bao, new BigDecimal("2"), false, null)).isNull();
        assertThat(PackFilter.lineBlocker("Bột", null, null, true, new BigDecimal("5"))).isNull();
        assertThat(PackFilter.lineBlocker("Bột", null, null, false, new BigDecimal("5"))).contains("chọn quy cách");
        assertThat(PackFilter.lineBlocker("Bột", bao, new BigDecimal("2"), true, null)).contains("không chọn cả hai");
        assertThat(PackFilter.lineBlocker("Bột", bao, null, false, null)).contains("số bao");
        assertThat(PackFilter.lineBlocker("Bột", null, null, true, null)).contains("số lượng lẻ");
    }

    @Test void freeQtyCountsOnlyUnreservedLotsOfThatPackaging() {   // 28/BE-11
        ItemPackaging bao25 = pack("Bao", "25"), bao10 = pack("Bao", "10");
        StockLot free = lotOf(bao25), held = lotOf(bao25), otherPack = lotOf(bao10);
        free.setQtyRemaining(new BigDecimal("500"));
        held.setQtyRemaining(new BigDecimal("50"));
        held.setReservedForDocId(UUID.randomUUID());
        otherPack.setQtyRemaining(new BigDecimal("99"));
        assertThat(StockTransfer.freeQty(List.of(free, held, otherPack), PackFilter.of(bao25))).isEqualByComparingTo("500");
        assertThat(PackFilter.shortMessage("Bột", bao25, "KG", StockTransfer.freeQty(List.of(free, held), PackFilter.of(bao25))))
                .isEqualTo("Bột: chỉ còn 20 Bao 25kg");
    }
}
