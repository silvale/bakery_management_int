package com.bakery.api.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.bakery.api.auth.dto.LoginRequest;
import com.bakery.api.auth.entity.RefreshToken;
import com.bakery.api.auth.entity.UserAccount;
import com.bakery.api.auth.repository.RefreshTokenRepository;
import com.bakery.api.auth.repository.RolePermissionRepository;
import com.bakery.api.auth.repository.ScreenRegistryRepository;
import com.bakery.api.auth.repository.UserAccountRepository;
import com.bakery.framework.entity.CommandRequest;
import com.bakery.framework.entity.CommandStatus;
import com.bakery.framework.entity.EntityStatus;
import com.bakery.framework.repository.CommandRequestRepository;
import com.bakery.framework.security.BakeryActorResolver;
import com.bakery.framework.security.BakeryUserPrincipal;
import com.bakery.framework.security.JwtAuthenticationFilter;
import com.bakery.framework.security.JwtTokenService;
import com.bakery.framework.security.properties.JwtProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** 31/BE-2: tài khoản đã xóa (INACTIVE) không đăng nhập, không làm mới token, không có quyền, bị thu hồi token khi xóa. Repository dựng bằng Proxy. */
class AccountStatusTest {

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type, java.util.function.BiFunction<String, Object[], Object> h) {
        return (T) java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (p, m, a) -> h.apply(m.getName(), a));
    }

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final JwtTokenService jwt = new JwtTokenService(new JwtProperties("test-secret-key-0123456789-0123456789-xx", 3_600_000L, 604_800_000L));
    private final UserAccount user = new UserAccount();
    private final List<RefreshToken> tokens = new ArrayList<>();
    private final List<CommandRequest> logs = new ArrayList<>();
    private int revokedAll;
    private AuthService auth;

    @BeforeEach
    void setUp() {
        user.setId(UUID.randomUUID());
        user.setUsername("nv1");
        user.setFullName("NV 1");
        user.setPasswordHash(encoder.encode("123456"));
        auth = new AuthService(
                stub(UserAccountRepository.class, (n, a) -> switch (n) {
                    case "findByUsername" -> "nv1".equals(a[0]) ? Optional.of(user) : Optional.empty();
                    case "findById", "findWithScopeById" -> Optional.of(user);
                    default -> null;
                }),
                stub(RefreshTokenRepository.class, (n, a) -> switch (n) {
                    case "findByTokenAndRevokedFalse" -> tokens.stream().filter(t -> t.getToken().equals(a[0]) && !t.isRevoked()).findFirst();
                    case "save" -> { if (!tokens.contains(a[0])) tokens.add((RefreshToken) a[0]); yield a[0]; }
                    case "revokeAllByUserId" -> { revokedAll++; tokens.forEach(t -> t.setRevoked(true)); yield null; }
                    default -> null;
                }),
                jwt, new JwtProperties("test-secret-key-0123456789-0123456789-xx", 3_600_000L, 604_800_000L), encoder,
                stub(CommandRequestRepository.class, (n, a) -> { if ("save".equals(n)) logs.add((CommandRequest) a[0]); return a[0]; }),
                stub(RolePermissionRepository.class, (n, a) -> List.of()),
                stub(ScreenRegistryRepository.class, (n, a) -> List.of()));
    }

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    // ── login ──

    @Test
    void activeUserLogsIn() {
        var r = auth.login(new LoginRequest("nv1", "123456"));
        assertThat(r.accessToken()).isNotBlank();
        assertThat(tokens).hasSize(1);
    }

    @Test
    void deletedUserCannotLogInEvenWithRightPassword() {
        user.setStatus(EntityStatus.INACTIVE);
        assertThatThrownBy(() -> auth.login(new LoginRequest("nv1", "123456")))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Tên đăng nhập hoặc mật khẩu không đúng.");
        assertThat(tokens).isEmpty();
        assertThat(logs).hasSize(1);
        assertThat(logs.get(0).getStatus()).isEqualTo(CommandStatus.FAILED);
        assertThat(logs.get(0).getNote()).contains("Tài khoản đã xóa");
    }

    @Test
    void deletedUserGetsSameErrorAsWrongPasswordOrUnknownUser() {
        user.setStatus(EntityStatus.INACTIVE);
        String deleted = catchMsg(() -> auth.login(new LoginRequest("nv1", "123456")));
        String wrong = catchMsg(() -> auth.login(new LoginRequest("nobody", "x")));
        assertThat(deleted).isEqualTo(wrong);
    }

    // ── refresh ──

    private RefreshToken issue() {
        auth.login(new LoginRequest("nv1", "123456"));
        return tokens.get(0);
    }

    @Test
    void activeUserRefreshes() {
        RefreshToken rt = issue();
        assertThat(auth.refresh(rt.getToken()).accessToken()).isNotBlank();
        assertThat(rt.isRevoked()).isFalse();
    }

    @Test
    void refreshOfDeletedUserIsRefusedAndTokenRevoked() {
        RefreshToken rt = issue();
        user.setStatus(EntityStatus.INACTIVE);
        assertThatThrownBy(() -> auth.refresh(rt.getToken()))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Tài khoản đã ngừng sử dụng. Vui lòng liên hệ Admin.");
        assertThat(rt.isRevoked()).isTrue();
        assertThatThrownBy(() -> auth.refresh(rt.getToken())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void meOfDeletedUserIsRefused() {
        user.setStatus(EntityStatus.INACTIVE);
        assertThatThrownBy(() -> auth.me(user.getId())).isInstanceOf(IllegalArgumentException.class);
    }

    // ── xóa tài khoản ──

    private UserAccountService userService(String actorId) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new BakeryUserPrincipal(actorId, "admin", "SUPER_ADMIN"), null, List.of()));
        return new UserAccountService(
                stub(UserAccountRepository.class, (n, a) -> switch (n) {
                    case "findById" -> Optional.of(user);
                    case "save" -> a[0];
                    default -> null;
                }),
                null,
                stub(CommandRequestRepository.class, (n, a) -> a == null ? null : a[0]),
                new BakeryActorResolver(), encoder,
                stub(RefreshTokenRepository.class, (n, a) -> { if ("revokeAllByUserId".equals(n)) revokedAll++; return null; }),
                null, null, null);
    }

    @Test
    void deletingAccountRevokesItsRefreshTokens() {
        userService(UUID.randomUUID().toString()).delete(user.getId());
        assertThat(user.getStatus()).isEqualTo(EntityStatus.INACTIVE);
        assertThat(revokedAll).isEqualTo(1);
    }

    @Test
    void cannotDeleteYourself() {
        assertThatThrownBy(() -> userService(user.getId().toString()).delete(user.getId()))
                .isInstanceOf(IllegalStateException.class).hasMessage("Không thể xóa chính tài khoản đang đăng nhập.");
        assertThat(user.getStatus()).isEqualTo(EntityStatus.ACTIVE);
        assertThat(revokedAll).isZero();
    }

    // ── bộ lọc JWT: token còn hạn của tài khoản đã xóa không còn đăng nhập ──

    private boolean authenticatedAfterFilter() throws Exception {
        String token = jwt.generateAccessToken(user.getId().toString(), "nv1", "BREAD_STAFF");
        var filter = new JwtAuthenticationFilter(jwt, stub(UserAccountRepository.class, (n, a) ->
                "existsByIdAndStatus".equals(n) ? user.getId().equals(a[0]) && user.getStatus() == a[1] : null));
        var req = new MockHttpServletRequest();
        req.addHeader("Authorization", "Bearer " + token);
        SecurityContextHolder.clearContext();
        filter.doFilter(req, new MockHttpServletResponse(), new MockFilterChain());
        return SecurityContextHolder.getContext().getAuthentication() != null;
    }

    @Test
    void jwtOfActiveUserIsAccepted() throws Exception { assertThat(authenticatedAfterFilter()).isTrue(); }

    @Test
    void jwtOfDeletedUserIsNotAuthenticated() throws Exception {
        user.setStatus(EntityStatus.INACTIVE);
        assertThat(authenticatedAfterFilter()).isFalse();
    }

    private static String catchMsg(Runnable r) {
        try { r.run(); return null; } catch (IllegalArgumentException e) { return e.getMessage(); }
    }
}
