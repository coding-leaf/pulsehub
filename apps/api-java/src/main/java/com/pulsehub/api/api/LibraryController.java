package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.CohesionDtos.LibraryGroupsResponse;
import com.pulsehub.api.api.dto.CohesionDtos.LibrarySuggestionsResponse;
import com.pulsehub.api.api.dto.LibraryExportRequest;
import com.pulsehub.api.api.dto.LibraryListResponse;
import com.pulsehub.api.api.dto.LibraryPatchRequest;
import com.pulsehub.api.api.dto.LibrarySaveRequest;
import com.pulsehub.api.api.dto.LibraryStatusResponse;
import com.pulsehub.api.api.dto.SavedEventItemResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.EventCohesionService;
import com.pulsehub.api.service.LibraryService;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authenticated REST endpoints for the personal intelligence library ({@code /api/v1/library}).
 */
@RestController
@RequestMapping("/api/v1/library")
@RequireAuth
public class LibraryController {

    private static final MediaType TEXT_MARKDOWN_UTF8 = new MediaType("text", "markdown", StandardCharsets.UTF_8);

    private final LibraryService libraryService;
    private final EventCohesionService eventCohesionService;

    public LibraryController(LibraryService libraryService) {
        this(libraryService, null);
    }

    @Autowired
    public LibraryController(
            LibraryService libraryService,
            ObjectProvider<EventCohesionService> eventCohesionServiceProvider
    ) {
        this.libraryService = libraryService;
        this.eventCohesionService = eventCohesionServiceProvider != null
                ? eventCohesionServiceProvider.getIfAvailable()
                : null;
    }

    @GetMapping
    public ApiResponse<LibraryListResponse> listLibrary(
            @RequestParam(name = "folder", required = false) String folder,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "tag", required = false) String tag,
            @RequestParam(name = "pinned_only", defaultValue = "false") boolean pinnedOnly,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "page_size", defaultValue = "20") int pageSize,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(libraryService.listLibrary(
                user.userId(), folder, q, tag, pinnedOnly, page, pageSize
        ));
    }

    @GetMapping("/groups")
    public ApiResponse<LibraryGroupsResponse> listGroups(
            @RequestParam(name = "folder", required = false) String folder,
            @CurrentUser AuthenticatedUser user
    ) {
        if (eventCohesionService == null) {
            throw new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "cohesion service unavailable");
        }
        return ApiResponse.ok(eventCohesionService.listLibraryGroups(user.userId(), folder));
    }

    @GetMapping("/suggestions")
    public ApiResponse<LibrarySuggestionsResponse> getSuggestions(
            @RequestParam(name = "event_id") String eventId,
            @CurrentUser AuthenticatedUser user
    ) {
        if (eventCohesionService == null) {
            throw new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "cohesion service unavailable");
        }
        return ApiResponse.ok(eventCohesionService.suggestForEvent(user.userId(), eventId));
    }

    @GetMapping("/status")
    public ApiResponse<LibraryStatusResponse> getStatus(
            @RequestParam(name = "event_ids", required = false) String eventIdsCsv,
            @CurrentUser AuthenticatedUser user
    ) {
        List<String> eventIds = (eventIdsCsv == null || eventIdsCsv.isBlank())
                ? List.of()
                : Arrays.stream(eventIdsCsv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        return ApiResponse.ok(libraryService.getStatus(user.userId(), eventIds));
    }

    @PostMapping("/items")
    public ApiResponse<SavedEventItemResponse> saveItem(
            @Valid @RequestBody LibrarySaveRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(libraryService.saveItem(user.userId(), request));
    }

    @PatchMapping("/items/{savedId}")
    public ApiResponse<SavedEventItemResponse> updateItem(
            @PathVariable("savedId") String savedId,
            @Valid @RequestBody LibraryPatchRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(libraryService.updateItem(user.userId(), savedId, request));
    }

    @DeleteMapping("/items/{savedId}")
    public ApiResponse<Map<String, Object>> deleteBySavedId(
            @PathVariable("savedId") String savedId,
            @CurrentUser AuthenticatedUser user
    ) {
        libraryService.deleteBySavedId(user.userId(), savedId);
        return ApiResponse.ok(Map.of("saved_id", savedId, "deleted", true));
    }

    @DeleteMapping("/by-event/{eventId}")
    public ApiResponse<Map<String, Object>> deleteByEventId(
            @PathVariable("eventId") String eventId,
            @CurrentUser AuthenticatedUser user
    ) {
        libraryService.deleteByEventId(user.userId(), eventId);
        return ApiResponse.ok(Map.of("event_id", eventId, "deleted", true));
    }

    @PostMapping(value = "/export.md", produces = "text/markdown; charset=UTF-8")
    public ResponseEntity<String> exportMarkdown(
            @Valid @RequestBody(required = false) LibraryExportRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        String markdown = libraryService.exportMarkdown(user, request);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(TEXT_MARKDOWN_UTF8);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("pulsehub-topic-brief.md", StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok()
                .headers(headers)
                .body(markdown);
    }
}
