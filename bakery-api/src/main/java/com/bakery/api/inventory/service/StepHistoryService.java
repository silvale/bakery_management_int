package com.bakery.api.inventory.service;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import com.bakery.api.auth.entity.UserAccount;
import com.bakery.api.auth.repository.UserAccountRepository;
import com.bakery.api.inventory.dto.StepHistoryEntry;
import com.bakery.api.inventory.entity.InventoryRequest;
import com.bakery.framework.audit.BakeryRevisionEntity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.hibernate.envers.AuditReaderFactory;
import org.hibernate.envers.RevisionType;
import org.hibernate.envers.query.AuditEntity;
import org.springframework.stereotype.Component;

/** 28/BE-13: lịch sử các bước của một phiếu kho, đọc từ bảng lịch sử (_HIS) — chỉ thấy phần đã commit. Gọi trong transaction đọc. */
@Component
@RequiredArgsConstructor
public class StepHistoryService {

    @PersistenceContext
    private EntityManager entityManager;
    private final UserAccountRepository userRepository;

    public List<StepHistoryEntry> of(UUID requestId, Function<String, String> label) {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = AuditReaderFactory.get(entityManager).createQuery()
                .forRevisionsOfEntity(InventoryRequest.class, false, true)
                .add(AuditEntity.id().eq(requestId))
                .add(AuditEntity.revisionType().ne(RevisionType.DEL))
                .addOrder(AuditEntity.revisionNumber().asc())
                .getResultList();
        List<StepHistory.Rev> revs = rows.stream().map(r -> {
            InventoryRequest snap = (InventoryRequest) r[0];
            BakeryRevisionEntity rev = (BakeryRevisionEntity) r[1];
            return new StepHistory.Rev(snap.getFlowStatus(), rev.getActor(), Instant.ofEpochMilli(rev.getTimestamp()), snap.getRejectedReason());
        }).toList();
        Map<String, String> names = new HashMap<>();
        List<UUID> ids = revs.stream().map(StepHistory.Rev::actor).distinct().map(StepHistoryService::uuid).filter(java.util.Objects::nonNull).toList();
        if (!ids.isEmpty()) {
            for (UserAccount u : userRepository.findAllById(ids)) names.put(u.getId().toString(), u.getFullName());
        }
        return StepHistory.build(revs, label, names);
    }

    private static UUID uuid(String s) {
        try { return UUID.fromString(s); } catch (RuntimeException e) { return null; }   // "SYSTEM" hoặc rỗng
    }
}
