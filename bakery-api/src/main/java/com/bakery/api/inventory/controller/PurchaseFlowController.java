package com.bakery.api.inventory.controller;

import java.io.IOException;
import java.time.LocalDate;
import java.util.UUID;

import com.bakery.api.inventory.dto.PurchaseFlowRequest;
import com.bakery.api.inventory.dto.PurchaseFlowResponse;
import com.bakery.api.inventory.service.PurchaseFlowService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 28/BE-3: phiếu nhập nhiều cấp của Kho Tổng. Quyền theo bước kiểm trong {@link PurchaseFlowService}
 * (cần biết trạng thái phiếu mới biết quyền nào).
 */
@RestController
@RequestMapping("/api/v1/purchase-flow")
@RequiredArgsConstructor
public class PurchaseFlowController {

    private final PurchaseFlowService service;

    @GetMapping
    public Page<PurchaseFlowResponse> list(@RequestParam(required = false) String flowStatus,
                                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                           @RequestParam(required = false) String q,
                                           @RequestParam(defaultValue = "0") int page,
                                           @RequestParam(defaultValue = "20") int size) {
        return service.list(flowStatus, from, to, q, page, size);
    }

    /** 28/BE-14: NCC đang hoạt động để chọn lúc tạo / đổi — {id, code, name}. Quyền CREATE hoặc SUPPLIER_CHANGE. */
    @GetMapping("/suppliers")
    public java.util.List<PurchaseFlowResponse.Ref> suppliers() { return service.suppliers(); }

    /** 28/BE-21: NL thuộc NCC kèm tồn, ngưỡng, mức nhập, số gợi ý nhập. Quyền CREATE. */
    @GetMapping("/items")
    public java.util.List<com.bakery.api.inventory.dto.PurchaseFlowItemResponse> items(@RequestParam UUID supplierId) { return service.items(supplierId); }

    @GetMapping("/{id}")
    public PurchaseFlowResponse detail(@PathVariable UUID id) { return service.detail(id); }

    @PostMapping
    public ResponseEntity<PurchaseFlowResponse> create(@RequestBody PurchaseFlowRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(body));
    }

    @PutMapping("/{id}")
    public PurchaseFlowResponse update(@PathVariable UUID id, @RequestBody PurchaseFlowRequest body) { return service.update(id, body); }

    @PostMapping("/{id}/approve")
    public PurchaseFlowResponse approve(@PathVariable UUID id) { return service.approve(id); }

    @PostMapping("/{id}/reject")
    public PurchaseFlowResponse reject(@PathVariable UUID id, @RequestBody PurchaseFlowRequest.Reject body) {
        return service.reject(id, body == null ? null : body.reason());
    }

    @PostMapping("/{id}/resubmit")
    public PurchaseFlowResponse resubmit(@PathVariable UUID id) { return service.resubmit(id); }

    @PostMapping("/{id}/send")
    public PurchaseFlowResponse send(@PathVariable UUID id) { return service.send(id); }

    @PostMapping("/{id}/receive")
    public PurchaseFlowResponse receive(@PathVariable UUID id, @RequestBody PurchaseFlowRequest.Receive body) { return service.receive(id, body); }

    @PostMapping("/{id}/cancel")
    public PurchaseFlowResponse cancel(@PathVariable UUID id) { return service.cancel(id); }

    @PostMapping("/{id}/settle")
    public PurchaseFlowResponse settle(@PathVariable UUID id, @RequestBody PurchaseFlowRequest.Settle body) {
        return service.settle(id, body == null ? null : body.note());
    }

    @PostMapping("/{id}/refill")
    public ResponseEntity<PurchaseFlowResponse> refill(@PathVariable UUID id, @RequestBody PurchaseFlowRequest.Refill body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.refill(id, body));
    }

    @PostMapping("/{id}/edit-locked")
    public PurchaseFlowResponse editLocked(@PathVariable UUID id, @RequestBody PurchaseFlowRequest.EditLocked body) {
        return service.editLocked(id, body);
    }

    @PostMapping("/{id}/attachments")
    public ResponseEntity<PurchaseFlowResponse.Att> addAttachment(@PathVariable UUID id,
                                                                  @RequestParam("file") MultipartFile file,
                                                                  @RequestParam(defaultValue = "RECEIVE") String kind) throws IOException {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.addAttachment(id, kind, file));
    }

    @DeleteMapping("/{id}/attachments/{aid}")
    public ResponseEntity<Void> deleteAttachment(@PathVariable UUID id, @PathVariable UUID aid) {
        service.deleteAttachment(id, aid);
        return ResponseEntity.noContent().build();
    }
}
