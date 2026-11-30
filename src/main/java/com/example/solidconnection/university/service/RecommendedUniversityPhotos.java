package com.example.solidconnection.university.service;

import com.example.solidconnection.university.dto.UnivApplyInfoRecommendsResponse;
import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class RecommendedUniversityPhotos implements AutoCloseable {

    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private static final Pattern LEGACY_BUCKET = Pattern.compile("solid-connection\\.s3([.-][a-z0-9-]+)?\\.amazonaws\\.com");
    private static final Pattern S3_ENDPOINT = Pattern.compile("s3([.-][a-z0-9-]+)?\\.amazonaws\\.com");
    private static final String BUCKET_PATH = "/solid-connection/";

    private final URI uploadOrigin;
    private final URI defaultOrigin;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final AsyncLoadingCache<URI, Boolean> availability = Caffeine.newBuilder()
            .maximumSize(2048)
            .expireAfterWrite(Duration.ofMinutes(1))
            .buildAsync((uri, executor) -> checkPhoto(uri));

    public RecommendedUniversityPhotos(
            @Value("${cloud.aws.cloudFront.url.uploaded}") URI uploadOrigin,
            @Value("${cloud.aws.cloudFront.url.default}") URI defaultOrigin
    ) {
        this.uploadOrigin = uploadOrigin;
        this.defaultOrigin = defaultOrigin;
    }

    public UnivApplyInfoRecommendsResponse withAvailablePhotos(UnivApplyInfoRecommendsResponse recommendations) {
        // 후보 조회 트랜잭션이 끝난 뒤 최대 6개 사진을 병렬로 확인한다.
        var checks = new HashMap<String, CompletableFuture<Boolean>>();
        for (var school : recommendations.recommendedUniversities()) {
            checks.computeIfAbsent(school.backgroundImageUrl(), value -> photoUri(value)
                    .map(availability::get)
                    .orElseGet(() -> CompletableFuture.completedFuture(false)));
        }
        return new UnivApplyInfoRecommendsResponse(recommendations.recommendedUniversities().stream()
                .filter(school -> checks.get(school.backgroundImageUrl()).join())
                .toList());
    }

    private Optional<URI> photoUri(String stored) {
        if (stored == null || stored.isBlank() || uploadOrigin.getHost() == null) {
            return Optional.empty();
        }
        try {
            URI source = URI.create(stored.strip().replace(" ", "%20"));
            String path = source.getRawPath();
            if (path == null || path.isBlank() || path.endsWith("/") || ("/" + path).contains("/svgs/placeholders/")) {
                return Optional.empty();
            }
            if (source.isAbsolute() && !"https".equalsIgnoreCase(source.getScheme()) && !"http".equalsIgnoreCase(source.getScheme())) {
                return Optional.empty();
            }
            if (source.getRawAuthority() != null) {
                String host = source.getHost();
                if (host == null) {
                    return Optional.empty();
                }
                if (S3_ENDPOINT.matcher(host).matches() && path.startsWith(BUCKET_PATH)) {
                    path = path.substring(BUCKET_PATH.length());
                } else if (!isUploadHost(host)) {
                    return Optional.empty();
                }
            }
            // 입력의 호스트나 리다이렉트를 따라가지 않고 서비스가 제공하는 CDN 경로만 조회한다.
            String cdnPath = "/" + path.replaceFirst("^/+", "");
            return Optional.of(uploadOrigin.resolve(cdnPath + (source.getRawQuery() == null ? "" : "?" + source.getRawQuery())));
        } catch (IllegalArgumentException exception) {
            return Optional.empty();
        }
    }

    private boolean isUploadHost(String host) {
        return host.equalsIgnoreCase(uploadOrigin.getHost()) || host.equalsIgnoreCase(defaultOrigin.getHost())
                || host.equalsIgnoreCase("cdn.upload.solid-connection.com") || host.equalsIgnoreCase("cdn.default.solid-connection.com")
                || LEGACY_BUCKET.matcher(host).matches();
    }

    private CompletableFuture<Boolean> checkPhoto(URI uri) {
        var request = HttpRequest.newBuilder(uri)
                .timeout(TIMEOUT)
                .method("HEAD", HttpRequest.BodyPublishers.noBody())
                .build();
        return client.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                .thenApply(response -> response.statusCode() == 200
                        && response.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT).startsWith("image/")
                        && response.headers().firstValueAsLong("Content-Length").orElse(-1) != 0)
                .exceptionally(exception -> false);
    }

    @Override
    @PreDestroy
    public void close() {
        client.close();
    }
}
