package com.bakery.api.auth.service;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.bakery.api.auth.entity.UserAccount;
import com.bakery.api.auth.repository.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 28/BE-16: họ tên người tạo từ {@code createdBy} (id tài khoản dạng chữ). Không cần quyền xem tài khoản. Một query theo khóa chính
 * cho cả trang; giá trị không phải id (vd "SYSTEM") giữ nguyên, id không còn tài khoản → null.
 */
@Component
@RequiredArgsConstructor
public class UserNames {

    private final UserAccountRepository users;

    /** createdBy → họ tên (hoặc chính giá trị đó nếu không phải id tài khoản). Khóa null bỏ qua. */
    public Map<String, String> of(Collection<String> actors) {
        Map<String, String> out = new HashMap<>();
        List<UUID> ids = actors.stream().filter(java.util.Objects::nonNull).distinct().map(a -> {
            UUID u = uuid(a);
            if (u == null) out.put(a, a);
            return u;
        }).filter(java.util.Objects::nonNull).toList();
        if (!ids.isEmpty()) for (UserAccount u : users.findAllById(ids)) out.put(u.getId().toString(), u.getFullName());
        return out;
    }

    public String of(String actor) { return actor == null ? null : of(List.of(actor)).get(actor); }

    private static UUID uuid(String s) {
        try { return UUID.fromString(s); } catch (RuntimeException e) { return null; }
    }
}
