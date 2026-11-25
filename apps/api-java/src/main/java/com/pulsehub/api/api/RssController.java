package com.pulsehub.api.api;

import com.pulsehub.api.notification.PersonalRssService;
import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Token-authenticated personal RSS 2.0 XML feed endpoint.
 */
@RestController
public class RssController {

    private static final MediaType APPLICATION_RSS_XML_UTF8 =
            new MediaType("application", "rss+xml", StandardCharsets.UTF_8);

    private final PersonalRssService personalRssService;

    public RssController(PersonalRssService personalRssService) {
        this.personalRssService = personalRssService;
    }

    @GetMapping(value = "/api/v1/rss/{rssToken}.xml", produces = "application/rss+xml; charset=UTF-8")
    public ResponseEntity<String> getPersonalRss(@PathVariable("rssToken") String rssToken) {
        String xml = personalRssService.renderPersonalRss(rssToken);
        return ResponseEntity.ok()
                .contentType(APPLICATION_RSS_XML_UTF8)
                .body(xml);
    }
}
