package com.srm.erp.service;

import com.srm.erp.common.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;

/**
 * Isolated document storage service enforcing:
 * - Magic-byte signature check (PDF, PNG, JPEG)
 * - SHA-256 integrity checksum
 * - UUID storage keys (never user-supplied paths)
 * - Normalized base-directory confinement check against path traversal
 */
@Service
public class DocumentStorageService {

    private static final Set<String> ALLOWED_MIME = Set.of("application/pdf", "image/png", "image/jpeg");
    private final Path baseDir;
    private final long maxBytes;

    public DocumentStorageService(
            @Value("${srm.storage.documents-dir:/var/lib/srm/documents}") String documentsDir,
            @Value("${srm.storage.max-document-bytes:10485760}") long maxBytes
    ) {
        this.baseDir = Path.of(documentsDir).toAbsolutePath().normalize();
        this.maxBytes = maxBytes;
    }

    public StoredDocument store(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Document file is required");
        }
        if (file.getSize() > maxBytes) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Document exceeds maximum size of 10 MB");
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Unable to read uploaded document");
        }

        String detectedMime = detectMimeByMagicBytes(bytes);
        if (detectedMime == null || !ALLOWED_MIME.contains(detectedMime)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Only valid PDF, PNG, and JPEG files are accepted");
        }

        String ext = switch (detectedMime) {
            case "application/pdf" -> ".pdf";
            case "image/png" -> ".png";
            default -> ".jpg";
        };
        String storageKey = UUID.randomUUID() + ext;
        Path target = resolveConfinedPath(storageKey);

        try {
            Files.createDirectories(baseDir);
            Files.write(target, bytes);
        } catch (IOException ex) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to persist uploaded document");
        }

        String originalName = sanitizeFilename(file.getOriginalFilename());
        return new StoredDocument(storageKey, originalName, detectedMime, bytes.length, sha256Hex(bytes));
    }

    public byte[] load(String storageKey) {
        Path target = resolveConfinedPath(storageKey);
        if (!Files.exists(target)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Stored document file not found");
        }
        try {
            return Files.readAllBytes(target);
        } catch (IOException ex) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to read document file");
        }
    }

    private Path resolveConfinedPath(String storageKey) {
        if (storageKey == null || storageKey.contains("/") || storageKey.contains("\\") || storageKey.contains("..")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid storage key");
        }
        Path resolved = baseDir.resolve(storageKey).normalize();
        if (!resolved.startsWith(baseDir)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Access outside storage directory is forbidden");
        }
        return resolved;
    }

    private String detectMimeByMagicBytes(byte[] bytes) {
        if (bytes.length >= 4 && bytes[0] == 0x25 && bytes[1] == 0x50 && bytes[2] == 0x44 && bytes[3] == 0x46) {
            return "application/pdf"; // %PDF
        }
        if (bytes.length >= 8
                && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47
                && bytes[4] == 0x0D && bytes[5] == 0x0A && bytes[6] == 0x1A && bytes[7] == 0x0A) {
            return "image/png";
        }
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        return null;
    }

    private String sanitizeFilename(String raw) {
        if (raw == null || raw.isBlank()) return "supplier-document";
        String cleaned = raw.replaceAll("[^A-Za-z0-9._ -]", "_");
        return cleaned.length() > 200 ? cleaned.substring(cleaned.length() - 200) : cleaned;
    }

    private String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(data));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public record StoredDocument(
            String storageKey,
            String originalFilename,
            String contentType,
            long sizeBytes,
            String sha256Checksum
    ) {}
}
