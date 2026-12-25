# User registration with Keycloak + local `UserProfile` (Option A)

Guide for adding registration to `restful-employee-api`. The app is an **OAuth2 resource server** and **Keycloak** (`http://localhost:8888/realms/employee`) is the issuer.

**Chosen approach (Option A: Keycloak registers, the app syncs):** users sign up on Keycloak's own registration page. After the first login the client calls `POST /api/v1/users/me`. The API reads the JWT claims and creates (or refreshes) a `UserProfile` row in Postgres. The API never handles passwords.

```
Client ──(1) register/login on Keycloak page──► Keycloak
Client ◄─(2) access token (JWT)────────────────  Keycloak
Client ──(3) POST /api/v1/users/me  (Bearer JWT)► API
API    ──(4) read claims, upsert UserProfile────► Postgres
```

---

## 1. Ownership rules

| Concern | Owner |
|---|---|
| Username, password, login, MFA, email verification | Keycloak |
| Roles (`ADMIN`, `EMPLOYEE`, `MANAGER`) | Keycloak (`realm_access.roles`, already mapped in `SecurityConfig`) |
| Phone, avatar, bio (and later a link to `Employee`) | App DB (`UserProfile`) |
| Link between the two | `UserProfile.keycloakId` = JWT `sub` claim |

- Never store passwords in the app DB.
- `sub` is the only stable key. `username` and `email` can change in Keycloak, so they are only a **cached copy** that gets refreshed on every sync.
- App-owned fields are **never** overwritten by a sync.
- The client never sends `keycloakId`. It always comes from the verified token.

---

## 2. Keycloak setup checklist

1. Realm `employee` → **Realm settings → Login** → enable **User registration**.
2. Optional: enable **Verify email**, and configure SMTP under **Realm settings → Email**.
3. **Realm settings → User registration → Default roles**: add `EMPLOYEE`. Otherwise new users are blocked by the `/api/v1/employees/**` rules.
4. On the frontend client (the one users log in with), check **Client scopes**: `basic`, `profile` and `email` must be *Default*. The access token then carries:
   `sub`, `preferred_username`, `email`, `email_verified`, `given_name`, `family_name`
5. Check this with the existing `GET /security` endpoint (`TestSecurityController`). Call it with a token and confirm the claims are present.

---

## 3. Files to create / change

```
src/main/java/co/istad/restfulemployeeapi/
├── domain/UserProfile.java                      (new)
├── repository/UserProfileRepository.java        (new)
├── dto/user/UserProfileResponse.java            (new)
├── dto/user/UpdateUserProfileRequest.java       (new)
├── mapper/UserProfileMapper.java                (new)
├── security/KeycloakClaims.java                 (new)
├── service/UserProfileService.java              (new)
├── service/impl/UserProfileServiceImpl.java     (new)
├── controller/UserProfileController.java        (new)
├── security/SecurityConfig.java                 (change)
├── config/OpenApiConfig.java                    (change, optional)
└── + auditing files, see §16
src/test/java/co/istad/restfulemployeeapi/
└── controller/UserProfileControllerTest.java    (new)
```

No new Gradle dependencies are needed. JPA, the resource server, validation, MapStruct, Lombok and `spring-security-test` are already in `build.gradle`.

---

## 4. Entity: `domain/UserProfile.java`

It follows the style of `Employee` (UUID string id, Lombok getters/setters). The unique constraint on `keycloak_id` matters: it is what stops two rows being created for one user (see §8).

```java
package co.istad.restfulemployeeapi.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(
        name = "user_profiles",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_user_profiles_keycloak_id",
                columnNames = "keycloak_id"
        )
)
public class UserProfile {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    // ---- Link to Keycloak (JWT "sub") ----
    @Column(name = "keycloak_id", nullable = false, updatable = false, length = 36)
    private String keycloakId;

    // ---- Cached from Keycloak, refreshed on each sync ----
    @Column(nullable = false, length = 100)
    private String username;

    @Column(length = 150)
    private String email;

    @Column(length = 100)
    private String firstName;

    @Column(length = 100)
    private String lastName;

    private Boolean emailVerified;

    // ---- Owned by the app, edited via PATCH /users/me ----
    @Column(length = 30)
    private String phoneNumber;

    private String avatarUrl;

    @Column(length = 500)
    private String bio;

    // ---- Auditing ----
    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    private Instant updatedAt;

    private Instant lastLoginAt;

}
```

> `email` is deliberately **not** unique. Keycloak already decides whether duplicate emails are allowed (Realm settings → Login → *Duplicate emails*). Enforcing it again here could make a valid Keycloak user fail to register in the app.

`ddl-auto: update` in `application.yaml` creates the table and the unique constraint on startup.

> Using Spring Data JPA auditing? See **§16**. It replaces `createdAt` / `updatedAt` above with an `Auditable` base class that also records `createdBy` / `updatedBy`.

---

## 5. Repository: `repository/UserProfileRepository.java`

```java
package co.istad.restfulemployeeapi.repository;

import co.istad.restfulemployeeapi.domain.UserProfile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface UserProfileRepository extends JpaRepository<UserProfile, String> {

    Optional<UserProfile> findByKeycloakId(String keycloakId);

}
```

---

## 6. DTOs

### `dto/user/UserProfileResponse.java`

```java
package co.istad.restfulemployeeapi.dto.user;

import java.time.Instant;

public record UserProfileResponse(

        String id,

        String keycloakId,

        String username,

        String email,

        String firstName,

        String lastName,

        Boolean emailVerified,

        String phoneNumber,

        String avatarUrl,

        String bio,

        Instant createdAt,

        Instant updatedAt,

        Instant lastLoginAt

) {
}
```

### `dto/user/UpdateUserProfileRequest.java`

Only **app-owned** fields go here. Username, email and names are changed in Keycloak (the account console), not here.

```java
package co.istad.restfulemployeeapi.dto.user;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record UpdateUserProfileRequest(

        @Pattern(regexp = "^\\+?[0-9 ]{6,20}$", message = "Phone number is invalid")
        String phoneNumber,

        @Size(max = 255, message = "Avatar URL must be at most 255 characters")
        String avatarUrl,

        @Size(max = 500, message = "Bio must be at most 500 characters")
        String bio

) {
}
```

Validation errors are already formatted by your `CustomExceptionHandling` (`MethodArgumentNotValidException` → `ErrorResponse` with `FieldErrorResponse` list).

---

## 7. Mapper: `mapper/UserProfileMapper.java`

Same MapStruct style as `EmployeeMapper`. Null fields in the PATCH body are ignored, so a client can update only one field.

```java
package co.istad.restfulemployeeapi.mapper;

import co.istad.restfulemployeeapi.domain.UserProfile;
import co.istad.restfulemployeeapi.dto.user.UpdateUserProfileRequest;
import co.istad.restfulemployeeapi.dto.user.UserProfileResponse;
import org.mapstruct.*;

@Mapper(
        componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.IGNORE
)
public interface UserProfileMapper {

    UserProfileResponse toResponse(UserProfile userProfile);

    @BeanMapping(nullValuePropertyMappingStrategy = NullValuePropertyMappingStrategy.IGNORE)
    void updateEntity(@MappingTarget UserProfile userProfile,
                      UpdateUserProfileRequest request);

}
```

---

## 8. Reading the token: `security/KeycloakClaims.java`

This small record keeps all claim names in one place, so the service doesn't depend on `Jwt` details and is easy to unit test.

```java
package co.istad.restfulemployeeapi.security;

import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

public record KeycloakClaims(

        String keycloakId,

        String username,

        String email,

        Boolean emailVerified,

        String firstName,

        String lastName

) {

    public static KeycloakClaims from(Jwt jwt) {

        String sub = jwt.getSubject();
        if (sub == null || sub.isBlank()) {
            // Happens when the "basic" client scope is missing in Keycloak
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Token has no subject (sub) claim"
            );
        }

        String username = jwt.getClaimAsString("preferred_username");

        return new KeycloakClaims(
                sub,
                username != null ? username : sub,
                jwt.getClaimAsString("email"),
                jwt.getClaimAsBoolean("email_verified"),
                jwt.getClaimAsString("given_name"),
                jwt.getClaimAsString("family_name")
        );
    }

}
```

---

## 9. Service

### `service/UserProfileService.java`

```java
package co.istad.restfulemployeeapi.service;

import co.istad.restfulemployeeapi.dto.user.UpdateUserProfileRequest;
import co.istad.restfulemployeeapi.dto.user.UserProfileResponse;
import co.istad.restfulemployeeapi.security.KeycloakClaims;
import co.istad.restfulemployeeapi.utils.PageResponse;

public interface UserProfileService {

    /**
     * Register (first call) or refresh (later calls) the profile
     * of the user who owns the token. Idempotent.
     */
    SyncResult syncFromToken(KeycloakClaims claims);

    UserProfileResponse getByKeycloakId(String keycloakId);

    UserProfileResponse updateMyProfile(String keycloakId, UpdateUserProfileRequest request);

    PageResponse<UserProfileResponse> getAllWithPage(int page, int size);

    record SyncResult(UserProfileResponse profile, boolean created) {
    }

}
```

### `service/impl/UserProfileServiceImpl.java`

How the register/sync logic works:

1. Look the profile up by `keycloakId`.
2. **Found:** refresh only the Keycloak-cached fields and `lastLoginAt`, then save. The result is `created = false`.
3. **Not found:** build a new profile from the claims and `saveAndFlush`. The result is `created = true`.
4. **Race:** two first requests from the same user can both reach step 3. The unique constraint makes the second insert fail with `DataIntegrityViolationException`. Catch it, read the row the other request inserted, and treat it as "already exists".

> `syncFromToken` is intentionally **not** `@Transactional`. If it were, the failed insert in step 4 would mark the whole transaction rollback-only, and the recovery read would fail as well. Each repository call (`save`, `saveAndFlush`, `findBy...`) runs in its own short transaction instead. When that insert transaction rolls back, Spring clears the persistence context, so the re-read in step 4 is clean.

```java
package co.istad.restfulemployeeapi.service.impl;

import co.istad.restfulemployeeapi.domain.UserProfile;
import co.istad.restfulemployeeapi.dto.user.UpdateUserProfileRequest;
import co.istad.restfulemployeeapi.dto.user.UserProfileResponse;
import co.istad.restfulemployeeapi.mapper.UserProfileMapper;
import co.istad.restfulemployeeapi.repository.UserProfileRepository;
import co.istad.restfulemployeeapi.security.KeycloakClaims;
import co.istad.restfulemployeeapi.service.UserProfileService;
import co.istad.restfulemployeeapi.utils.PageResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserProfileServiceImpl implements UserProfileService {

    private final UserProfileRepository userProfileRepository;
    private final UserProfileMapper userProfileMapper;

    // NOT @Transactional on purpose (see the note above)
    @Override
    public SyncResult syncFromToken(KeycloakClaims claims) {

        var existing = userProfileRepository.findByKeycloakId(claims.keycloakId());

        if (existing.isPresent()) {
            UserProfile profile = existing.get();
            applyKeycloakClaims(profile, claims);
            profile.setLastLoginAt(Instant.now());
            UserProfile saved = userProfileRepository.save(profile);
            return new SyncResult(userProfileMapper.toResponse(saved), false);
        }

        UserProfile profile = new UserProfile();
        profile.setKeycloakId(claims.keycloakId());
        applyKeycloakClaims(profile, claims);
        profile.setLastLoginAt(Instant.now());

        try {
            UserProfile saved = userProfileRepository.saveAndFlush(profile);
            log.info("Registered new user profile for keycloakId={}", claims.keycloakId());
            return new SyncResult(userProfileMapper.toResponse(saved), true);
        } catch (DataIntegrityViolationException e) {
            // Another request registered this user at the same moment
            log.debug("Concurrent registration for keycloakId={}, re-reading", claims.keycloakId());
            UserProfile winner = userProfileRepository.findByKeycloakId(claims.keycloakId())
                    .orElseThrow(() -> e);
            return new SyncResult(userProfileMapper.toResponse(winner), false);
        }
    }

    @Transactional(readOnly = true)
    @Override
    public UserProfileResponse getByKeycloakId(String keycloakId) {
        return userProfileMapper.toResponse(findOrThrow(keycloakId));
    }

    @Transactional
    @Override
    public UserProfileResponse updateMyProfile(String keycloakId, UpdateUserProfileRequest request) {
        UserProfile profile = findOrThrow(keycloakId);
        userProfileMapper.updateEntity(profile, request);
        // Dirty checking saves the changes when the transaction commits
        return userProfileMapper.toResponse(profile);
    }

    @Transactional(readOnly = true)
    @Override
    public PageResponse<UserProfileResponse> getAllWithPage(int page, int size) {

        Page<UserProfile> result = userProfileRepository.findAll(
                PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"))
        );

        return PageResponse.<UserProfileResponse>builder()
                .content(result.getContent().stream().map(userProfileMapper::toResponse).toList())
                .pageNumber(result.getNumber())
                .size(result.getSize())
                .totalElements(result.getTotalElements())
                .totalPages(result.getTotalPages())
                .build();
    }

    // ---------- helpers ----------

    private UserProfile findOrThrow(String keycloakId) {
        return userProfileRepository.findByKeycloakId(keycloakId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "User profile not found. Call POST /api/v1/users/me to register first."
                ));
    }

    /** Copies only the Keycloak-owned fields; app-owned fields are untouched. */
    private void applyKeycloakClaims(UserProfile profile, KeycloakClaims claims) {
        profile.setUsername(claims.username());
        profile.setEmail(claims.email());
        profile.setEmailVerified(claims.emailVerified());
        profile.setFirstName(claims.firstName());
        profile.setLastName(claims.lastName());
    }

}
```

> This uses Spring's `org.springframework.transaction.annotation.Transactional`, not `jakarta.transaction.Transactional` like `EmployeeServiceImpl`. Spring's version supports `readOnly = true`.

---

## 10. Controller: `controller/UserProfileController.java`

`@AuthenticationPrincipal Jwt jwt` gives you the verified token. The user's identity always comes from there, never from a path variable or the request body.

```java
package co.istad.restfulemployeeapi.controller;

import co.istad.restfulemployeeapi.dto.user.UpdateUserProfileRequest;
import co.istad.restfulemployeeapi.dto.user.UserProfileResponse;
import co.istad.restfulemployeeapi.security.KeycloakClaims;
import co.istad.restfulemployeeapi.service.UserProfileService;
import co.istad.restfulemployeeapi.utils.PageResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
public class UserProfileController {

    private final UserProfileService service;

    /**
     * Register (201) on first call, refresh cached Keycloak data (200) afterwards.
     * Call this once right after login.
     */
    @PostMapping("/me")
    public ResponseEntity<UserProfileResponse> registerOrSync(@AuthenticationPrincipal Jwt jwt) {

        var result = service.syncFromToken(KeycloakClaims.from(jwt));

        return ResponseEntity
                .status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(result.profile());
    }

    @GetMapping("/me")
    public UserProfileResponse getMyProfile(@AuthenticationPrincipal Jwt jwt) {
        return service.getByKeycloakId(jwt.getSubject());
    }

    @PatchMapping("/me")
    public UserProfileResponse updateMyProfile(@AuthenticationPrincipal Jwt jwt,
                                               @Valid @RequestBody UpdateUserProfileRequest request) {
        return service.updateMyProfile(jwt.getSubject(), request);
    }

    // ADMIN only (enforced in SecurityConfig)
    @GetMapping
    public PageResponse<UserProfileResponse> getAllProfiles(
            @RequestParam(required = false, defaultValue = "0") int page,
            @RequestParam(required = false, defaultValue = "8") int size
    ) {
        return service.getAllWithPage(page, size);
    }

}
```

### Endpoint summary

| Method | Path | Access | Response |
|---|---|---|---|
| `POST` | `/api/v1/users/me` | any authenticated user | `201` created / `200` refreshed |
| `GET` | `/api/v1/users/me` | any authenticated user | `200`, or `404` if not registered yet |
| `PATCH` | `/api/v1/users/me` | any authenticated user | `200`, `400` on validation error |
| `GET` | `/api/v1/users?page=&size=` | `ADMIN` | `200` paged list |

---

## 11. `security/SecurityConfig.java` changes

Only `apiFilterChain` changes. The `/me` matcher **must come before** `/api/v1/users/**`, because Spring uses the first matcher that fits. `/me` only requires `authenticated()`, so a freshly registered user without roles can still reach it.

```java
@Bean
public SecurityFilterChain apiFilterChain(HttpSecurity http) {

    http.authorizeHttpRequests(
                    request ->
                            request
                                    .requestMatchers(
                                            "/swagger-ui.html/**",
                                            "/swagger-ui/**",
                                            "/v3/api-docs/**",
                                            "/security/**"
                                    ).permitAll()

                                    // ---- User profile (new) ----
                                    .requestMatchers("/api/v1/users/me").authenticated()
                                    .requestMatchers("/api/v1/users/**").hasRole("ADMIN")

                                    // ---- Existing rules ----
                                    .requestMatchers(HttpMethod.DELETE, "/api/v1/employees/**").hasRole("ADMIN")
                                    .requestMatchers("/api/v1/employees/**").hasAnyRole("ADMIN", "EMPLOYEE", "MANAGER")
                                    .anyRequest().authenticated())
            // .httpBasic(...) removed: a resource server only accepts Bearer tokens
            .oauth2ResourceServer(
                    oauth2 -> oauth2
                            .jwt(
                                    jwt -> jwt.jwtAuthenticationConverter(converter())
                            )
            )
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(
                    s -> s.sessionCreationPolicy(
                            SessionCreationPolicy.STATELESS
                    )
            );

    return http.build();
}
```

Optional: if you want `authentication.getName()` to return the username instead of the UUID, add this line in `converter()`. The code above reads `jwt.getSubject()` directly, so it keeps working either way.

```java
converter.setPrincipalClaimName("preferred_username");
```

After removing `.httpBasic`, these imports become unused and can be deleted: `Customizer`, `User`, `UserDetails`, `UserDetailsService`, `InMemoryUserDetailsManager`.

---

## 12. `config/OpenApiConfig.java` (optional, for Swagger UI)

Swagger is currently set up for **basic** auth, which won't work once `httpBasic` is gone. Switch it to a Bearer JWT so you can paste a Keycloak token into the *Authorize* button.

```java
package co.istad.restfulemployeeapi.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI customOpenApi() {
        return new OpenAPI()
                .components(new Components()
                        .addSecuritySchemes("bearerAuth",
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"));
    }

}
```

> The current file also imports `aQute.bnd.annotation.jpms.Open`, which is unused (an IDE auto-import accident). This version drops it.

---

## 13. Test: `src/test/java/.../controller/UserProfileControllerTest.java`

This uses `spring-security-test`'s `jwt()` so no running Keycloak is needed. Note that `jwt()` does **not** run your custom role converter, so roles must be passed with `.authorities(...)`.

```java
package co.istad.restfulemployeeapi.controller;

import co.istad.restfulemployeeapi.dto.user.UserProfileResponse;
import co.istad.restfulemployeeapi.security.KeycloakClaims;
import co.istad.restfulemployeeapi.security.SecurityConfig;
import co.istad.restfulemployeeapi.service.UserProfileService;
import co.istad.restfulemployeeapi.service.UserProfileService.SyncResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(UserProfileController.class)
@Import(SecurityConfig.class)
class UserProfileControllerTest {

    private static final String SUB = "7d1c2b9e-0000-4000-8000-000000000001";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    UserProfileService service;

    private UserProfileResponse sample() {
        return new UserProfileResponse(
                "p-1", SUB, "sokpor", "sokpor@example.com", "Sok", "Por", true,
                null, null, null, Instant.now(), Instant.now(), Instant.now()
        );
    }

    @Test
    void firstCall_registers_returns201() throws Exception {
        given(service.syncFromToken(any(KeycloakClaims.class)))
                .willReturn(new SyncResult(sample(), true));

        mvc.perform(post("/api/v1/users/me")
                        .with(jwt().jwt(j -> j
                                .subject(SUB)
                                .claim("preferred_username", "sokpor")
                                .claim("email", "sokpor@example.com"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.keycloakId").value(SUB));
    }

    @Test
    void secondCall_returns200() throws Exception {
        given(service.syncFromToken(any(KeycloakClaims.class)))
                .willReturn(new SyncResult(sample(), false));

        mvc.perform(post("/api/v1/users/me").with(jwt().jwt(j -> j.subject(SUB))))
                .andExpect(status().isOk());
    }

    @Test
    void noToken_returns401() throws Exception {
        mvc.perform(post("/api/v1/users/me"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void invalidPhone_returns400() throws Exception {
        mvc.perform(patch("/api/v1/users/me")
                        .with(jwt().jwt(j -> j.subject(SUB)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "phoneNumber": "abc" }
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    void listAll_requiresAdmin() throws Exception {
        mvc.perform(get("/api/v1/users")
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_EMPLOYEE"))))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/v1/users")
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk());
    }

}
```

> Spring Boot 4 notes: `@WebMvcTest` now lives in `org.springframework.boot.webmvc.test.autoconfigure` (from `spring-boot-starter-webmvc-test`), and `@MockBean` was replaced by `@MockitoBean`. If your IDE can't resolve the import, check the package for your exact Boot version.

Run it with: `./gradlew test --tests '*UserProfileControllerTest'`

---

## 14. Manual end-to-end test

1. Start Keycloak and the app (`./gradlew bootRun`, port `8282`).
2. Register a new user through Keycloak's register page. Open the login page of your frontend client and click **Register**, or open
   `http://localhost:8888/realms/employee/protocol/openid-connect/registrations?client_id=<client>&response_type=code&scope=openid&redirect_uri=<uri>`.
3. Get an access token. Use Postman → Authorization → *OAuth 2.0* → *Authorization Code (with PKCE)*, with auth URL `.../protocol/openid-connect/auth` and token URL `.../protocol/openid-connect/token`.
4. Register:
   ```bash
   curl -i -X POST http://localhost:8282/api/v1/users/me -H "Authorization: Bearer $TOKEN"
   ```
   Expect `201 Created` and a new row in `user_profiles`.
5. Run the same command again. Expect `200 OK` and still a single row.
6. Update an app-owned field:
   ```bash
   curl -i -X PATCH http://localhost:8282/api/v1/users/me \
     -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
     -d '{"phoneNumber":"+855 12 345 678"}'
   ```
7. Change the user's email in the Keycloak admin console, log in again (new token), and call `POST /me`. The email updates and `phoneNumber` is still there.
8. With a non-admin token, `GET /api/v1/users` returns `403`. With an admin token it returns `200`.

---

## 15. Known limitations / later improvements

- **User deleted in Keycloak:** the profile is left orphaned. Later options: a soft-delete flag, a scheduled cleanup job that uses the Admin API, or a Keycloak event-listener/webhook that calls the API on `DELETE_ACCOUNT`.
- **Sync only on `POST /me`:** if the client forgets to call it, `GET /me` returns 404. If you want this to be invisible to the client, move the sync into a `OncePerRequestFilter` that runs after the bearer-token filter. Throttle it with `lastLoginAt` so it doesn't hit the DB on every request.
- **Link to `Employee`:** add `@OneToOne @JoinColumn(name = "employee_id") private Employee employee;` to `UserProfile` once you decide how users map to employees (admin assigns it, or match by email).
- **Schema management:** `ddl-auto: update` is fine for development. Use Flyway/Liquibase before production.

---

## 16. Spring Data JPA auditing

Section 4 fills the timestamps with Hibernate's `@CreationTimestamp` / `@UpdateTimestamp`. Spring Data JPA auditing replaces those and also records **who** made each change. Here, "who" is the Keycloak user from the JWT. Put the audit fields in a reusable base class so `Employee` and `Department` can use them later.

### 16.1 Files

```
src/main/java/co/istad/restfulemployeeapi/
├── config/JpaAuditingConfig.java        (new)
├── security/JwtAuditorAware.java        (new)
├── domain/Auditable.java                (new)
├── domain/UserProfile.java              (change: extends Auditable)
└── dto/user/UserProfileResponse.java    (change: add createdBy / updatedBy)
```

No new dependency is needed. Auditing is part of `spring-boot-starter-data-jpa`.

### 16.2 Turn on auditing: `config/JpaAuditingConfig.java`

Put `@EnableJpaAuditing` in its **own** config class, not on `RestfulEmployeeApiApplication`. If it sits on the main class, slice tests such as `@WebMvcTest` (§13) try to start JPA auditing without JPA and fail with *"JPA metamodel must not be empty"*.

```java
package co.istad.restfulemployeeapi.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

@Configuration
@EnableJpaAuditing(auditorAwareRef = "jwtAuditorAware")
public class JpaAuditingConfig {
}
```

### 16.3 Who is the current user: `security/JwtAuditorAware.java`

Spring calls this before every insert and update to fill `@CreatedBy` / `@LastModifiedBy`. It stores the JWT `sub` (the Keycloak user id), which is the same stable key as `UserProfile.keycloakId`. Writes that have no logged-in user (startup data, scheduled jobs) are recorded as `"system"`.

```java
package co.istad.restfulemployeeapi.security;

import org.springframework.data.domain.AuditorAware;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component("jwtAuditorAware")
public class JwtAuditorAware implements AuditorAware<String> {

    private static final String SYSTEM = "system";

    @Override
    public Optional<String> getCurrentAuditor() {

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();

        if (auth == null
                || !auth.isAuthenticated()
                || auth instanceof AnonymousAuthenticationToken) {
            return Optional.of(SYSTEM);
        }

        if (auth.getPrincipal() instanceof Jwt jwt) {
            return Optional.ofNullable(jwt.getSubject());
            // Prefer readable names? Use this instead
            // (usernames can change in Keycloak, sub never does):
            // return Optional.ofNullable(jwt.getClaimAsString("preferred_username"));
        }

        return Optional.of(auth.getName());
    }

}
```

### 16.4 Base class: `domain/Auditable.java`

```java
package co.istad.restfulemployeeapi.domain;

import jakarta.persistence.Column;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.MappedSuperclass;
import lombok.Getter;
import lombok.Setter;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedBy;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.Instant;

@Getter
@Setter
@MappedSuperclass
@EntityListeners(AuditingEntityListener.class)
public abstract class Auditable {

    @CreatedDate
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @CreatedBy
    @Column(nullable = false, updatable = false, length = 100)
    private String createdBy;

    @LastModifiedDate
    private Instant updatedAt;

    @LastModifiedBy
    @Column(length = 100)
    private String updatedBy;

}
```

The field names stay `createdAt` / `updatedAt`, so `UserProfileMapper` and the service's `Sort.by("createdAt")` keep working unchanged.

### 16.5 Update `domain/UserProfile.java`

Extend `Auditable` and **delete** the `createdAt` / `updatedAt` fields along with their `@CreationTimestamp` / `@UpdateTimestamp` imports. Keep `lastLoginAt`: it is business data, not an audit field.

```java
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(
        name = "user_profiles",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_user_profiles_keycloak_id",
                columnNames = "keycloak_id"
        )
)
public class UserProfile extends Auditable {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "keycloak_id", nullable = false, updatable = false, length = 36)
    private String keycloakId;

    @Column(nullable = false, length = 100)
    private String username;

    @Column(length = 150)
    private String email;

    @Column(length = 100)
    private String firstName;

    @Column(length = 100)
    private String lastName;

    private Boolean emailVerified;

    @Column(length = 30)
    private String phoneNumber;

    private String avatarUrl;

    @Column(length = 500)
    private String bio;

    private Instant lastLoginAt;

    // createdAt, createdBy, updatedAt, updatedBy come from Auditable
}
```

### 16.6 Expose it in `dto/user/UserProfileResponse.java` (optional)

Add two fields. MapStruct maps them automatically by name, including fields inherited from `Auditable`.

```java
public record UserProfileResponse(
        String id,
        String keycloakId,
        String username,
        String email,
        String firstName,
        String lastName,
        Boolean emailVerified,
        String phoneNumber,
        String avatarUrl,
        String bio,
        Instant createdAt,
        String createdBy,      // new
        Instant updatedAt,
        String updatedBy,      // new
        Instant lastLoginAt
) {
}
```

If you add these, update `sample()` in `UserProfileControllerTest` (§13) to pass the two extra arguments.

### 16.7 Existing data and other entities

- **Existing rows:** `ddl-auto: update` can't add a `NOT NULL` column (`created_by`) to a table that already has rows. If `user_profiles` already exists from testing §4, drop the table once (dev only) or temporarily remove `nullable = false`.
- **`Employee` / `Department`:** to audit them too, add `extends Auditable`. The same `NOT NULL` caveat applies, because those tables already contain data. Either backfill them first (`UPDATE employees SET created_at = now(), created_by = 'system'`) or start with the columns nullable.

### 16.8 How it behaves

| Action | `createdBy` / `createdAt` | `updatedBy` / `updatedAt` |
|---|---|---|
| First `POST /users/me` | user's `sub` / now | user's `sub` / now |
| Later `POST /users/me` (sync) | unchanged | user's `sub` / now. Changes on every sync because `lastLoginAt` changes |
| `PATCH /users/me` | unchanged | user's `sub` / now |
| Admin edits someone else (future) | unchanged | **admin's** `sub` |

Notes:
- Auditing runs through JPA lifecycle callbacks (`@PrePersist` / `@PreUpdate`). It works for `save`, `saveAndFlush` and dirty checking, so it covers everything in §9. It does **not** run for bulk `@Modifying @Query` updates or native SQL, so set the columns yourself in those.
- The race handling in §9 is unaffected. The failed insert is rolled back together with its audit values.
- Quick check: after `POST /me`, run `SELECT username, created_by, created_at, updated_by FROM user_profiles;`. `created_by` should equal the token's `sub`.
