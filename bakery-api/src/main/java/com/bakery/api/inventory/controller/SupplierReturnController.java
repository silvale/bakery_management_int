package com.bakery.api.inventory.controller;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.bakery.api.inventory.dto.PurchaseFlowResponse;
import com.bakery.api.inventory.dto.SupplierReturnRequest;
import com.bakery.api.inventory.dto.SupplierReturnResponse;
import com.bakery.api.inventory.service.SupplierReturnService;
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

/** 28/BE-4: phiếu trả NCC. Quyền theo bước kiểm trong {@link SupplierReturnService}. */
@RestController
@RequestMapping("/api/v1/supplier-returns")
@RequiredArgsConstructor
public class SupplierReturnController {

    private final SupplierReturnService service;

    @GetMapping
    public Page<SupplierReturnResponse> list(@RequestParam(required = false) String flowStatus,
                                             @RequestParam(required = false) String returnGroup,
                                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                             @RequestParam(defaultValue = "0") int page,
                                             @RequestParam(defaultValue = "20") int size) {
        return service.list(flowStatus, returnGroup, from, to, page, size);
    }

    @GetMapping("/returnable")
    public List<SupplierReturnResponse.Returnable> returnable(@RequestParam UUID purchaseId) { return service.returnable(purchaseId); }

    @GetMapping("/{id}")
    public SupplierReturnResponse detail(@PathVariable UUID id) { return service.detail(id); }

    @PostMapping
    public ResponseEntity<SupplierReturnResponse> create(@RequestBody SupplierReturnRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(body));
    }

    @PutMapping("/{id}")
    public SupplierReturnResponse update(@PathVariable UUID id, @RequestBody SupplierReturnRequest body) { return service.update(id, body); }

    @PostMapping("/{id}/approve")
    public SupplierReturnResponse approve(@PathVariable UUID id) { return service.approve(id); }

    @PostMapping("/{id}/reject")
    public SupplierReturnResponse reject(@PathVariable UUID id, @RequestBody SupplierReturnRequest.Reject body) {
        return service.reject(id, body == null ? null : body.reason());
    }

    @PostMapping("/{id}/resubmit")
    public SupplierReturnResponse resubmit(@PathVariable UUID id) { return service.resubmit(id); }

    @PostMapping("/{id}/handover")
    public SupplierReturnResponse handover(@PathVariable UUID id) { return service.handover(id); }

    @PutMapping("/{id}/amount")
    public SupplierReturnResponse amount(@PathVariable UUID id, @RequestBody SupplierReturnRequest.Amount body) {
        return service.setAmount(id, body == null ? null : body.refundAmount());
    }

    @PostMapping("/{id}/attachments")
    public ResponseEntity<PurchaseFlowResponse.Att> addAttachment(@PathVariable UUID id, @RequestParam("file") MultipartFile file,
                                                                  @RequestParam(defaultValue = "RETURN") String kind) throws IOException {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.addAttachment(id, kind, file));
    }

    @DeleteMapping("/{id}/attachments/{aid}")
    public ResponseEntity<Void> deleteAttachment(@PathVariable UUID id, @PathVariable UUID aid) {
        service.deleteAttachment(id, aid);
        return ResponseEntity.noContent().build();
    }
}
