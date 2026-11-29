package com.example.solidconnection.university.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.solidconnection.university.dto.UnivApplyInfoPreviewResponse;
import com.example.solidconnection.university.dto.UnivApplyInfoRecommendsResponse;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RecommendedUniversityPhotosTest {

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private HttpServer cdn;
    private RecommendedUniversityPhotos photos;

    @BeforeEach
    void setUp() throws IOException {
        cdn = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        cdn.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requests.add(exchange.getRequestMethod() + " " + path);
            int status = switch (path) {
                case "/missing" -> 404;
                case "/redirect" -> 302;
                default -> 200;
            };
            exchange.getResponseHeaders().set("Content-Type", path.equals("/invalid") ? "text/html" : "image/webp");
            exchange.getResponseHeaders().set("Content-Length", path.equals("/empty") ? "0" : "42");
            if (status == 302) {
                exchange.getResponseHeaders().set("Location", "/valid");
            }
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        cdn.start();
        var origin = URI.create("http://127.0.0.1:" + cdn.getAddress().getPort());
        photos = new RecommendedUniversityPhotos(origin, URI.create("https://cdn.example.test"));
    }

    @AfterEach
    void tearDown() {
        photos.close();
        cdn.stop(0);
    }

    @Test
    void 실제_이미지만_응답하고_같은_파일의_확인_결과를_재사용한다() {
        var candidates = new UnivApplyInfoRecommendsResponse(List.of(
                school(1, "valid"), school(2, "missing"), school(3, "invalid"),
                school(4, "redirect"), school(5, "empty"),
                school(6, "https://solid-connection.s3.ap-northeast-2.amazonaws.com/valid")));

        var first = photos.withAvailablePhotos(candidates);
        var cached = photos.withAvailablePhotos(candidates);

        assertThat(first.recommendedUniversities()).extracting(UnivApplyInfoPreviewResponse::id).containsExactly(1L, 6L);
        assertThat(cached).isEqualTo(first);
        assertThat(requests).containsExactlyInAnyOrder("HEAD /valid", "HEAD /missing", "HEAD /invalid", "HEAD /redirect", "HEAD /empty");
    }

    @Test
    void 과거_S3_경로는_업로드_CDN으로_변환하고_외부_URL과_빈_경로는_제외한다() {
        var candidates = new UnivApplyInfoRecommendsResponse(List.of(
                school(1, "https://s3.ap-northeast-2.amazonaws.com/solid-connection/valid"),
                school(2, "https://other.example.test/valid"), school(3, null),
                school(4, "resize/"), school(5, "/svgs/placeholders/university.svg"),
                school(6, "https://cdn.example.test/valid")));

        var result = photos.withAvailablePhotos(candidates);

        assertThat(result.recommendedUniversities()).extracting(UnivApplyInfoPreviewResponse::id).containsExactly(1L, 6L);
        assertThat(requests).containsExactly("HEAD /valid");
    }

    private UnivApplyInfoPreviewResponse school(long id, String photo) {
        return new UnivApplyInfoPreviewResponse(id, "", "", "", "", "", "", photo, 1, List.of());
    }
}
