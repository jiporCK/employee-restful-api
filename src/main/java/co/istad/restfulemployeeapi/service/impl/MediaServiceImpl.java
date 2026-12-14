package co.istad.restfulemployeeapi.service.impl;

import co.istad.restfulemployeeapi.dto.media.MediaResponse;
import co.istad.restfulemployeeapi.service.MediaService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class MediaServiceImpl implements MediaService {

    @Value("${media.location}")
    private String mediaLocation;

    @Value("${media.client-url}")
    private String clientUrl;

    @Value("${media.base-url}")
    private String baseUrl;

    // image/jpeg, image/png,..
    private static final Set<String> ALLOWED_TYPES =
            Set.of("image/jpeg", "image/png");

    @Override
    public MediaResponse uploadSingle(MultipartFile file) {

        try {
            if (!ALLOWED_TYPES.contains(file.getContentType())) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Accept only JPEG or PNG"
                );
            }

            // 1. Extract extension
            String extension = StringUtils.getFilenameExtension(
                    file.getOriginalFilename()
            );

            // 2. Generate new name
            String newName = UUID.randomUUID() + "."  + extension;

            // 3. Copy to media location
            Path uploadPath = Path.of(mediaLocation)
                    .toAbsolutePath()
                    .normalize();

            Path target = uploadPath.resolve(newName);

            Files.copy(file.getInputStream(), target, StandardCopyOption.REPLACE_EXISTING);

            return MediaResponse.builder()
                    .fileName(newName)
                    .size( Files.size(target) )
                    .contentType( Files.probeContentType(target) )
                    .url(
                            baseUrl + clientUrl + "/" + newName
                    )
                    .build();

        } catch (IOException e) {
            throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "Unable to upload media"
            );
        }

    }

    @Override
    public MediaResponse getMediaByName(String name) {

        try {
            Path uploadPath = Path.of(mediaLocation)
                    .toAbsolutePath()
                    .normalize();

            Path target = uploadPath.resolve(name);

            String contentType = Files.probeContentType(target);

            long size = Files.size(target);

            return MediaResponse.builder()
                    .fileName(name)
                    .contentType(contentType)
                    .size(size)
                    .url(
                            baseUrl + clientUrl + "/" + name
                    )
                    .build();

        } catch (IOException e) {
            throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "Unable to get media"
            );
        }

    }

    @Override
    public List<MediaResponse> uploadMultiple(List<MultipartFile> files) {

        List<MediaResponse> mediaResponses = new ArrayList<>();

        files.forEach(
                file -> {
                    mediaResponses.add(
                            this.uploadSingle(file)
                    );
                }
        );

        return mediaResponses;

    }


}
