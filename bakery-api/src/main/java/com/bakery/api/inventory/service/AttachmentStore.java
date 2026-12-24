package com.bakery.api.inventory.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

import com.bakery.api.inventory.entity.Attachment;
import com.bakery.api.inventory.repository.AttachmentRepository;
import com.bakery.api.master.dto.UploadProperties;
import com.bakery.framework.exception.ResourceNotFoundException;
import com.bakery.framework.security.BakeryActorResolver;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/** 28: lưu ảnh đính kèm phiếu kho (nhận hàng, trả NCC): kiểm đuôi + dung lượng như ảnh mặt hàng, tối đa {@link #MAX} ảnh / phiếu / loại. */
@Component
@RequiredArgsConstructor
public class AttachmentStore {

    static final int MAX = 5;
    private static final String PREFIX = "/api/v1/uploads/";

    private final UploadProperties uploadProps;
    private final AttachmentRepository repository;
    private final BakeryActorResolver actorResolver;
    private Path uploadDir;

    @PostConstruct
    void init() throws IOException {
        uploadDir = Paths.get(uploadProps.getDir()).toAbsolutePath().normalize();
        Files.createDirectories(uploadDir);
    }

    /** Quy tắc thuần: tên file hợp lệ thì trả đuôi, ngược lại ném lỗi nghiệp vụ. */
    static String extensionOf(String originalName, java.util.List<String> allowed) {
        String name = originalName != null ? originalName : "";
        String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase() : "";
        if (!allowed.contains(ext)) {
            throw new IllegalStateException("Định dạng ảnh không được phép. Chấp nhận: " + String.join(", ", allowed));
        }
        return ext;
    }

    public Attachment save(UUID ownerId, String kind, MultipartFile file) throws IOException {
        if (repository.countByOwnerIdAndKind(ownerId, kind) >= MAX) throw new IllegalStateException("Mỗi phiếu tối đa " + MAX + " ảnh");
        if (file == null || file.isEmpty()) throw new IllegalStateException("Chưa chọn ảnh");
        long maxBytes = (long) uploadProps.getMaxSizeMb() * 1024 * 1024;
        if (file.getSize() > maxBytes) throw new IllegalStateException("Ảnh vượt quá giới hạn " + uploadProps.getMaxSizeMb() + "MB");
        String ext = extensionOf(file.getOriginalFilename(), uploadProps.getAllowedTypes());
        String fileName = UUID.randomUUID() + "." + ext;
        Files.copy(file.getInputStream(), uploadDir.resolve(fileName), StandardCopyOption.REPLACE_EXISTING);
        Attachment a = new Attachment();
        a.setOwnerId(ownerId);
        a.setKind(kind);
        a.setUrl(PREFIX + fileName);
        a.setCreatedBy(actorResolver.currentUsername());
        return repository.save(a);
    }

    public void delete(UUID ownerId, UUID attachmentId) {
        Attachment a = repository.findById(attachmentId).filter(x -> x.getOwnerId().equals(ownerId))
                .orElseThrow(() -> new ResourceNotFoundException("Attachment", attachmentId));
        repository.delete(a);
        if (a.getUrl() != null && a.getUrl().startsWith(PREFIX)) {
            try { Files.deleteIfExists(uploadDir.resolve(a.getUrl().substring(PREFIX.length())).normalize()); }
            catch (IOException ignored) { /* file mồ côi không ảnh hưởng nghiệp vụ */ }
        }
    }
}
