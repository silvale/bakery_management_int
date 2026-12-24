package com.bakery.api.production.controller;

import java.time.LocalDate;
import java.util.UUID;

import com.bakery.api.production.dto.ProcessingDto.*;
import com.bakery.api.production.dto.ProductionPoolDto.ConfirmRequest;
import com.bakery.api.production.dto.ProductionPoolDto.Doc;
import com.bakery.api.production.service.ProcessingService;
import com.bakery.api.production.service.ProductionPickService;
import com.bakery.api.production.service.RepackService;
import com.bakery.api.production.dto.RepackDto;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 28/BE-5: Bộ phận Gia công. Quyền (màn PROCESSING) kiểm trong service. */
@RestController
@RequestMapping("/api/v1/processing")
@RequiredArgsConstructor
public class ProcessingController {

    private final ProcessingService service;
    private final ProductionPickService pickService;
    private final RepackService repackService;

    @GetMapping("/{wh}")
    public View view(@PathVariable UUID wh) { return service.view(wh); }

    @GetMapping("/{wh}/docs")
    public Page<DocRow> docs(@PathVariable UUID wh, @RequestParam(required = false) String status,
                             @RequestParam(required = false) String waiting,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                             @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return service.docs(wh, status, waiting, from, to, page, size);
    }

    /** 28/BE-14: phiếu gia công + phiếu lấy NL của nó. */
    @GetMapping("/production/{productionRequestId}")
    public ProductionDetail productionDetail(@PathVariable UUID productionRequestId) { return service.productionDetail(productionRequestId); }

    @PostMapping("/{wh}/production")
    public ResponseEntity<CreatedProduction> production(@PathVariable UUID wh, @RequestBody ProductionBody body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.createProduction(wh, body));
    }

    @PostMapping("/{wh}/returns")
    public ResponseEntity<CreatedReturn> returns(@PathVariable UUID wh, @RequestBody ReturnBody body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.returnMaterial(wh, body));
    }

    @PostMapping("/{wh}/repack")
    public ResponseEntity<RepackDto.Doc> repack(@PathVariable UUID wh, @RequestBody RepackDto.CreateBody body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(repackService.create(wh, body));
    }

    @GetMapping("/repack/{id}")
    public RepackDto.Doc repackDetail(@PathVariable UUID id) { return repackService.detail(id); }

    @PostMapping("/repack/{id}/pick")
    public RepackDto.Doc repackPick(@PathVariable UUID id, @RequestBody RepackDto.PickBody body) { return repackService.pick(id, body); }

    @PostMapping("/repack/{id}/complete")
    public RepackDto.Doc repackComplete(@PathVariable UUID id, @RequestBody RepackDto.CompleteBody body) { return repackService.complete(id, body); }

    @PostMapping("/repack/{id}/cancel")
    public RepackDto.Doc repackCancel(@PathVariable UUID id) { return repackService.cancel(id); }

    @PostMapping("/picks/{id}/submit")
    public Doc submit(@PathVariable UUID id, @RequestBody ConfirmRequest body) { return pickService.submit(id, body); }

    @PostMapping("/picks/{id}/approve")
    public Doc approve(@PathVariable UUID id, @RequestBody(required = false) ConfirmRequest body) { return pickService.approvePick(id, body); }

    @PostMapping("/picks/{id}/send-back")
    public Doc sendBack(@PathVariable UUID id, @RequestBody SendBackBody body) { return pickService.sendBack(id, body == null ? null : body.note()); }
}
