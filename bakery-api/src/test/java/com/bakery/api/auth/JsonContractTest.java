package com.bakery.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.bakery.api.auth.dto.AuthProfile;
import com.bakery.api.auth.dto.LoginResponse;
import com.bakery.api.auth.dto.UserRoleResponse;
import com.bakery.api.inventory.dto.InventoryRequestLineResponse;
import com.bakery.api.inventory.dto.InventoryRequestResponse;
import com.bakery.api.inventory.dto.StockLotResponse;
import com.bakery.api.master.dto.ItemResponse;
import com.bakery.api.master.dto.SupplierRequest;
import com.bakery.api.master.dto.SupplierResponse;
import com.bakery.framework.metadata.ReferenceValue;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

/**
 * Contract JSON của 11 (§7): tên field boolean phải đúng từng chữ, và KHÔNG xuất hiện dạng thứ hai
 * (vd {@code cashPurchase}, {@code system}, {@code admin}). Dùng ObjectMapper cấu hình như Spring Boot.
 */
class JsonContractTest {

    private final ObjectMapper mapper = Jackson2ObjectMapperBuilder.json().build();

    private JsonNode json(Object o) { return mapper.valueToTree(o); }

    @Test
    void supplierUsesIsCashPurchase() throws Exception {
        SupplierResponse r = new SupplierResponse();
        r.setCashPurchase(true);
        JsonNode n = json(r);
        assertThat(n.get("isCashPurchase").asBoolean()).isTrue();
        assertThat(n.has("cashPurchase")).isFalse();

        SupplierRequest req = mapper.readValue(
                "{\"code\":\"C\",\"name\":\"Chợ\",\"isCashPurchase\":true}", SupplierRequest.class);
        assertThat(req.isCashPurchase()).isTrue();
        assertThat(mapper.readValue("{\"code\":\"C\",\"name\":\"x\"}", SupplierRequest.class).isCashPurchase()).isNull();   // không gửi = giữ nguyên
    }

    @Test
    void roleUsesIsSystem() {
        UserRoleResponse r = new UserRoleResponse();
        r.setSystem(true);
        JsonNode n = json(r);
        assertThat(n.get("isSystem").asBoolean()).isTrue();
        assertThat(n.has("system")).isFalse();
    }

    @Test
    void roleExposesCanEditPermissions() {   // 18: FE không đoán theo code
        UserRoleResponse r = new UserRoleResponse();
        r.setCanEditPermissions(true);
        JsonNode n = json(r);
        assertThat(n.get("canEditPermissions").asBoolean()).isTrue();
        assertThat(n.has("editPermissions")).isFalse();
    }

    @Test
    void authResponsesUseIsAdmin() {
        AuthProfile p = new AuthProfile(UUID.randomUUID(), "u", "U", new ReferenceValue("STORE_WH_STAFF", "NV"), true,
                List.of(), List.of(), Map.of());
        assertThat(json(p).get("isAdmin").asBoolean()).isTrue();
        assertThat(json(p).has("admin")).isFalse();
        JsonNode login = json(LoginResponse.of(UUID.randomUUID(), "u", "U", null, "R", "N", "a", "r", p));
        assertThat(login.get("isAdmin").asBoolean()).isTrue();
        assertThat(login.has("admin")).isFalse();
        assertThat(login.has("permissionMap")).isTrue();
    }

    @Test
    void priceAndEditFlagsKeepTheirNames() {
        InventoryRequestResponse r = new InventoryRequestResponse();
        r.setPriceHidden(true);
        r.setPriceMissing(true);
        r.setCreatedByMe(true);
        r.setCanEdit(true);
        r.setCanUnpay(true);
        JsonNode n = json(r);
        for (String f : List.of("priceHidden", "priceMissing", "createdByMe", "canEdit", "canUnpay")) {
            assertThat(n.get(f).asBoolean()).as(f).isTrue();
        }
        InventoryRequestLineResponse l = new InventoryRequestLineResponse();
        l.setPriceHidden(true);
        l.setUnitCost(null);
        assertThat(json(l).get("priceHidden").asBoolean()).isTrue();
        assertThat(json(l).get("unitCost").isNull()).isTrue();

        ItemResponse i = new ItemResponse();
        i.setPriceHidden(true);
        assertThat(json(i).get("priceHidden").asBoolean()).isTrue();
        StockLotResponse s = new StockLotResponse();
        s.setPriceHidden(true);
        s.setUnitCost(BigDecimal.ZERO);
        assertThat(json(s).get("priceHidden").asBoolean()).isTrue();
    }

    /** 16/BE-2: cờ inUse của quy cách ra đúng tên; name vẫn có (lấy từ unit). Request: id + isDefault, name bỏ qua. */
    @Test
    void packagingExposesInUseAndName() throws Exception {
        ItemResponse.PackagingResponse p = new ItemResponse.PackagingResponse();
        p.setCode("BAO"); p.setName("Bao"); p.setQtyPerPack(BigDecimal.TEN); p.setInUse(true);
        JsonNode n = json(p);
        assertThat(n.get("inUse").asBoolean()).isTrue();
        assertThat(n.get("name").asText()).isEqualTo("Bao");
        assertThat(n.has("code")).isTrue();

        var req = mapper.readValue("{\"id\":\"" + UUID.randomUUID() + "\",\"code\":\"BAO\",\"name\":\"gõ tay\",\"qtyPerPack\":25,\"isDefault\":true,\"inUse\":true}",
                com.bakery.api.master.service.ItemService.PackagingRequest.class);
        assertThat(req.isDefault()).isTrue();
        assertThat(req.id()).isNotNull();
        assertThat(req.qtyPerPack()).isEqualByComparingTo("25");
    }

    @Test
    void warehouseUsesIsFlagNames() throws Exception {   // 22: tên theo spec
        var r = new com.bakery.api.master.dto.WarehouseResponse();
        r.setCanReceivePurchase(true);
        r.setProductionSource(true);
        r.setCanStoreSemi(true);
        r.setDeliveryHold(true);
        r.setSalesPoint(true);
        r.setCanExportExternal(true);
        r.setKind(com.bakery.api.master.entity.WarehouseKind.INTERNAL);
        JsonNode n = json(r);
        for (String f : List.of("canReceivePurchase", "isProductionSource", "canStoreSemi", "isDeliveryHold", "isSalesPoint", "canExportExternal")) {
            assertThat(n.get(f).asBoolean()).as(f).isTrue();
        }
        for (String f : List.of("productionSource", "deliveryHold", "salesPoint", "warehouseType")) assertThat(n.has(f)).as(f).isFalse();
        assertThat(n.get("kind").asText()).isEqualTo("INTERNAL");
        assertThat(n.has("sortOrder")).isTrue();

        var req = mapper.readValue("{\"code\":\"K\",\"name\":\"x\",\"isSalesPoint\":true,\"isDeliveryHold\":true,\"isProductionSource\":true,"
                + "\"canReceivePurchase\":true,\"kind\":\"EXTERNAL\",\"sortOrder\":7}", com.bakery.api.master.dto.WarehouseRequest.class);
        assertThat(req.isSalesPoint()).isTrue();
        assertThat(req.isDeliveryHold()).isTrue();
        assertThat(req.isProductionSource()).isTrue();
        assertThat(req.canReceivePurchase()).isTrue();
        assertThat(req.kind()).isEqualTo(com.bakery.api.master.entity.WarehouseKind.EXTERNAL);
        assertThat(req.sortOrder()).isEqualTo(7);
        assertThat(req.canStoreSemi()).isNull();   // không gửi = giữ nguyên
    }

    @Test
    void warehouseKhoTongFieldsUseSpecNames() throws Exception {   // 28/BE-1
        var r = new com.bakery.api.master.dto.WarehouseResponse();
        r.setPurchaseWorkflow(true);
        r.setReturnHold(true);
        r.setProcessingKind(com.bakery.api.master.entity.ProcessingKind.PACKING);
        r.setProcessingSource(new com.bakery.api.master.dto.WarehouseResponse.WarehouseRef(java.util.UUID.randomUUID(), "TONG", "Kho Lưu trữ"));
        JsonNode n = json(r);
        assertThat(n.get("isPurchaseWorkflow").asBoolean()).isTrue();
        assertThat(n.get("isReturnHold").asBoolean()).isTrue();
        assertThat(n.get("processingKind").asText()).isEqualTo("PACKING");
        assertThat(n.get("processingSource").get("code").asText()).isEqualTo("TONG");
        assertThat(n.has("processingOutput")).isTrue();
        for (String f : List.of("purchaseWorkflow", "returnHold")) assertThat(n.has(f)).as(f).isFalse();

        var req = mapper.readValue("{\"code\":\"K\",\"name\":\"x\",\"isPurchaseWorkflow\":true,\"isReturnHold\":false,"
                + "\"processingKind\":\"PROCESSING\",\"processingSourceId\":\"" + java.util.UUID.randomUUID() + "\"}",
                com.bakery.api.master.dto.WarehouseRequest.class);
        assertThat(req.isPurchaseWorkflow()).isTrue();
        assertThat(req.isReturnHold()).isFalse();
        assertThat(req.processingKind()).isEqualTo(com.bakery.api.master.entity.ProcessingKind.PROCESSING);
        assertThat(req.processingSourceId()).isNotNull();
        assertThat(req.processingOutputId()).isNull();
    }

    @Test
    void itemResponseCarriesRepackPackaging() throws Exception {   // 28/BE-1
        var r = new com.bakery.api.master.dto.ItemResponse();
        r.setRepackPackaging(new com.bakery.api.master.dto.ItemResponse.RepackPackaging(java.util.UUID.randomUUID(), "Bao", new java.math.BigDecimal("10")));
        JsonNode n = json(r);
        assertThat(n.get("repackPackaging").get("name").asText()).isEqualTo("Bao");
        assertThat(n.get("repackPackaging").get("qtyPerPack").decimalValue()).isEqualByComparingTo("10");
    }
}
