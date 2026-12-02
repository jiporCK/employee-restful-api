# Implementing `uploadSingle`

How to build a local-disk file upload with the existing setup: `media.location`, `media.client-url`, `media.base-url` and `MediaResponse`.

---

## 1. Controller endpoint (`MediaController`)

Add a POST method:

- `@PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)`
- Parameter: `@RequestPart("file") MultipartFile file` (`@RequestParam` also works for form-data)
- `@ResponseStatus(HttpStatus.CREATED)`, since a resource is created
- Return `mediaService.uploadSingle(file)`

---

## 2. Service logic (`MediaServiceImpl.uploadSingle`)

### a) Validate first
- `file.isEmpty()` → throw `ResponseStatusException(HttpStatus.BAD_REQUEST, ...)`
- Check `file.getContentType()` against an allow-list, e.g. `image/jpeg`, `image/png`, `image/webp`. Never trust user uploads blindly.

### b) Generate a new filename (don't save under the original name)
Why:
- Two users uploading `profile.jpg` would overwrite each other.
- The original name could contain `../` (path traversal).

How:
- Get the extension from `file.getOriginalFilename()`. Use `StringUtils.getFilenameExtension(...)` from `org.springframework.util`.
- New name: `UUID.randomUUID() + "." + extension`

### c) Make sure the upload folder exists
- `Files.createDirectories(uploadPath)`. It does nothing if the folder already exists.

### d) Resolve the target path safely
- `Path target = uploadPath.resolve(newName).normalize();`
- Optional safety check: `target.startsWith(uploadPath)`

### e) Save the file
- `Files.copy(file.getInputStream(), target, StandardCopyOption.REPLACE_EXISTING)`
- Or: `file.transferTo(target)`

### f) Build the response
| Field         | Value                                   |
|---------------|-----------------------------------------|
| `fileName`    | `newName`                               |
| `contentType` | `file.getContentType()`                 |
| `size`        | `file.getSize()`                        |
| `url`         | built the same way as `getMediaByName`  |

### g) Handle errors
- Wrap the I/O in try/catch. Catch `IOException` and throw `HttpStatus.INTERNAL_SERVER_ERROR`, like the existing method.

---

## 3. Size limits (`application.yaml`)

Spring's default is **1MB** per file, so most phone photos fail without this.

Add it under the **existing** `spring:` key. Do not create a second `spring:` block.

```yaml
spring:
  servlet:
    multipart:
      max-file-size: 10MB
      max-request-size: 10MB
```

---

## 4. Code implementation

### `MediaController`

```java
@PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
@ResponseStatus(HttpStatus.CREATED)
public MediaResponse uploadSingle(@RequestPart("file") MultipartFile file) {
    return mediaService.uploadSingle(file);
}
```

Extra imports:
```java
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.multipart.MultipartFile;
```

### `MediaServiceImpl`: basic version (no validation)

Just saves the file and returns the response. Good for checking the upload flow end to end first.

```java
@Value("${media.base-url}")
private String baseUrl;

@Override
public MediaResponse uploadSingle(MultipartFile file) {

    String extension = StringUtils.getFilenameExtension(file.getOriginalFilename());
    String newName = UUID.randomUUID() + "." + extension;

    try {
        Path uploadPath = Path.of(mediaLocation).toAbsolutePath().normalize();
        Files.createDirectories(uploadPath);

        Path target = uploadPath.resolve(newName);
        Files.copy(file.getInputStream(), target, StandardCopyOption.REPLACE_EXISTING);

        return MediaResponse.builder()
                .fileName(newName)
                .contentType(file.getContentType())
                .size(file.getSize())
                .url(baseUrl + clientUrl + "/" + newName)
                .build();

    } catch (IOException e) {
        throw new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR, "Unable to upload file");
    }
}
```

> ⚠️ Anyone can upload any file type or size, and a file with no extension is saved as `<uuid>.null`. Switch to the full version below before you rely on it.

### `MediaServiceImpl`: full version (with validation)

```java
@Value("${media.base-url}")
private String baseUrl;

private static final Set<String> ALLOWED_TYPES =
        Set.of("image/jpeg", "image/png", "image/webp");

@Override
public MediaResponse uploadSingle(MultipartFile file) {

    // a) Validate
    if (file == null || file.isEmpty()) {
        throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST, "File is required");
    }

    String contentType = file.getContentType();
    if (contentType == null || !ALLOWED_TYPES.contains(contentType)) {
        throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST, "Only JPEG, PNG and WEBP are allowed");
    }

    // b) Generate a new filename
    String extension = StringUtils.getFilenameExtension(file.getOriginalFilename());
    if (extension == null || extension.isBlank()) {
        throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST, "File must have an extension");
    }
    String newName = UUID.randomUUID() + "." + extension.toLowerCase();

    try {
        // c) Make sure the folder exists
        Path uploadPath = Path.of(mediaLocation).toAbsolutePath().normalize();
        Files.createDirectories(uploadPath);

        // d) Resolve the target path safely
        Path target = uploadPath.resolve(newName).normalize();
        if (!target.startsWith(uploadPath)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Invalid file path");
        }

        // e) Save the file
        Files.copy(file.getInputStream(), target, StandardCopyOption.REPLACE_EXISTING);

        // f) Build the response
        return MediaResponse.builder()
                .fileName(newName)
                .contentType(contentType)
                .size(file.getSize())
                .url(buildUrl(newName))
                .build();

    } catch (IOException e) {
        // g) Handle errors
        throw new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR, "Unable to upload file");
    }
}

private String buildUrl(String fileName) {
    return baseUrl + clientUrl + "/" + fileName;
}
```

Extra imports:
```java
import org.springframework.util.StringUtils;

import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.UUID;
```

> `buildUrl` is the helper from section 6. Use it in `getMediaByName` too.

---

## 5. Testing in Postman

- **Method:** `POST`
- **URL:** `{{baseUrl}}/api/v1/medias`. Check that `baseUrl` doesn't already include `/api/v1` 😄
- **Body** → `form-data` → key `file` → change its type from *Text* to **File** → pick an image
- Do **not** set the `Content-Type` header manually. Postman adds it with the boundary.
- **Expected:** `201 Created` with the JSON response, and the `url` opens the image in the browser.

---

## 6. Cleanup tip

URL building now exists in two methods. Move it into a small private helper:

```
private String buildUrl(String fileName)
```

That way you only change it in one place.

---

## 7. More features

### `MediaService` interface: add these methods

```java
List<MediaResponse> uploadMultiple(List<MultipartFile> files);

void deleteByName(String name);

List<MediaResponse> findAll();
```

Import: `java.util.List`

---

### 7.1 Upload multiple

Reuses `uploadSingle`, so each file goes through the same validation and save logic.

**Controller**
```java
@PostMapping(value = "/multiple", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
@ResponseStatus(HttpStatus.CREATED)
public List<MediaResponse> uploadMultiple(@RequestPart("files") List<MultipartFile> files) {
    return mediaService.uploadMultiple(files);
}
```

**Service**
```java
@Override
public List<MediaResponse> uploadMultiple(List<MultipartFile> files) {

    if (files == null || files.isEmpty()) {
        throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST, "At least one file is required");
    }

    return files.stream()
            .map(this::uploadSingle)
            .toList();
}
```

**Size limit:** `max-request-size` covers the *whole* request, so raise it above `max-file-size`:
```yaml
spring:
  servlet:
    multipart:
      max-file-size: 10MB
      max-request-size: 50MB
```

**Postman**
- `POST {{baseUrl}}/api/v1/medias/multiple`
- Body → `form-data` → add **several rows, all with the key `files`**, each set to type **File**
- Expected: `201 Created` with a JSON array

> ⚠️ If one file fails validation, the files before it are already saved. That's fine for now; handling it properly (rollback / cleanup) is a later improvement.

---

### 7.2 Delete by name

**Controller**
```java
@DeleteMapping("/{name}")
@ResponseStatus(HttpStatus.NO_CONTENT)
public void deleteByName(@PathVariable String name) {
    mediaService.deleteByName(name);
}
```

**Service**
```java
@Override
public void deleteByName(String name) {

    Path uploadPath = Path.of(mediaLocation).toAbsolutePath().normalize();
    Path target = uploadPath.resolve(name).normalize();

    // Stop names like "../application.yaml" from escaping the uploads folder
    if (!target.startsWith(uploadPath)) {
        throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST, "Invalid file name");
    }

    if (!Files.exists(target)) {
        throw new ResponseStatusException(
                HttpStatus.NOT_FOUND, "Media not found");
    }

    try {
        Files.delete(target);
    } catch (IOException e) {
        throw new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR, "Unable to delete file");
    }
}
```

**Postman**
- `DELETE {{baseUrl}}/api/v1/medias/<uuid>.jpg`
- Expected: `204 No Content`; calling it again gives `404`

---

### 7.3 Load all medias

**Controller**
```java
@GetMapping
public List<MediaResponse> findAll() {
    return mediaService.findAll();
}
```

> No conflict with `GET /{name}`: `/api/v1/medias` matches this one, and `/api/v1/medias/profile.jpg` matches `getMediaByName`.

**Service**
```java
@Override
public List<MediaResponse> findAll() {

    Path uploadPath = Path.of(mediaLocation).toAbsolutePath().normalize();

    if (!Files.exists(uploadPath)) {
        return List.of();
    }

    // try-with-resources: Files.list keeps the directory open until closed
    try (Stream<Path> paths = Files.list(uploadPath)) {

        return paths
                .filter(Files::isRegularFile)
                .map(this::toMediaResponse)
                .toList();

    } catch (IOException e) {
        throw new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR, "Unable to load media");
    }
}

private MediaResponse toMediaResponse(Path path) {
    try {
        String fileName = path.getFileName().toString();

        return MediaResponse.builder()
                .fileName(fileName)
                .contentType(Files.probeContentType(path))
                .size(Files.size(path))
                .url(buildUrl(fileName))
                .build();

    } catch (IOException e) {
        throw new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR, "Unable to read file info");
    }
}
```

Extra import: `java.util.stream.Stream`

> `toMediaResponse` is a separate method because `Files.size` and `Files.probeContentType` throw `IOException`, which a stream lambda can't throw directly. You can reuse it in `getMediaByName` too.

**Postman**
- `GET {{baseUrl}}/api/v1/medias`
- Expected: `200 OK` with a JSON array of every file in `uploads/`

> 💡 Hidden files like macOS's `.DS_Store` will show up too. Add `.filter(p -> !p.getFileName().toString().startsWith("."))` to skip them.

---

### Endpoint summary

| Method   | URL                         | Action          | Success |
|----------|-----------------------------|-----------------|---------|
| `POST`   | `/api/v1/medias`            | Upload single   | 201     |
| `POST`   | `/api/v1/medias/multiple`   | Upload multiple | 201     |
| `GET`    | `/api/v1/medias`            | Load all        | 200     |
| `GET`    | `/api/v1/medias/{name}`     | Get by name     | 200     |
| `DELETE` | `/api/v1/medias/{name}`     | Delete by name  | 204     |

Extra controller imports for this section: `DeleteMapping`, `java.util.List`.
