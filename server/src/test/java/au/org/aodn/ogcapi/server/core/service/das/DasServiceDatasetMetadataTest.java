package au.org.aodn.ogcapi.server.core.service.das;

import au.org.aodn.ogcapi.server.core.configuration.Config;
import au.org.aodn.ogcapi.server.core.model.DatasetMetadata;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * What the portal gets from dataset_metadata. DAS is called through the RestTemplate that Config
 * builds, and the result is written with a mapper that drops nulls, the same as the app mapper
 * set up in Config.init.
 */
public class DasServiceDatasetMetadataTest {

    private static final DasProperties PROPS = new DasProperties(
            "http://localhost:5000", null, "test-secret", "",
            Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofMinutes(2));

    private MockRestServiceServer server;
    private DasService dasService;
    private ObjectMapper appMapper;

    @BeforeEach
    public void setUp() {
        RestTemplate template = new Config().createDasRestTemplate(PROPS);
        server = MockRestServiceServer.bindTo(template).build();
        dasService = new DasService(PROPS, template, mock(WebClient.class), new ObjectMapper());

        appMapper = new ObjectMapper();
        appMapper.setDefaultPropertyInclusion(
                JsonInclude.Value.construct(JsonInclude.Include.NON_NULL, JsonInclude.Include.USE_DEFAULTS));
    }

    private JsonNode fetch(String uuid, String dasJson) throws Exception {
        server.expect(requestTo(PROPS.host() + "/api/v1/das/metadata/" + uuid))
                .andRespond(withSuccess(dasJson, MediaType.APPLICATION_JSON));

        ResponseEntity<DatasetMetadata> response = dasService.getDatasetMetadata(uuid);
        server.verify();

        return appMapper.readTree(appMapper.writeValueAsString(response.getBody()));
    }

    @Test
    public void testTypeAndTimeArePassedToPortal() throws Exception {
        // A cloud optimised key and the original_netcdfs key. The extra field is one DAS may add
        // later, it must not break the call.
        JsonNode body = fetch("09d9ce5c-8224-4a59-97df-30a4a9e7038b", """
                {
                  "satellite_l3c": {
                    "uuid": "09d9ce5c-8224-4a59-97df-30a4a9e7038b",
                    "dname": "satellite_l3c",
                    "lat": {"min": -70.0, "max": 20.0},
                    "lng": {"min": 70.0, "max": 190.0},
                    "depth": null,
                    "type": "cloud_optimised",
                    "time": null,
                    "new_das_field": 1
                  },
                  "original_netcdfs": {
                    "uuid": "09d9ce5c-8224-4a59-97df-30a4a9e7038b",
                    "dname": "original_netcdfs",
                    "lat": {"min": -45.2, "max": -9.8},
                    "lng": {"min": 110.1, "max": 156.0},
                    "depth": null,
                    "type": "data_index",
                    "time": {"min_date": 20150707, "max_date": 20251130}
                  }
                }
                """);

        JsonNode original = body.get("original_netcdfs");
        assertEquals("data_index", original.get("type").asText());
        assertEquals(20150707, original.get("time").get("min_date").asInt());
        assertEquals(20251130, original.get("time").get("max_date").asInt());
        assertEquals(-45.2, original.get("lat").get("min").asDouble());
        assertEquals(156.0, original.get("lng").get("max").asDouble());

        JsonNode co = body.get("satellite_l3c");
        assertEquals("cloud_optimised", co.get("type").asText());
        assertTrue(co.get("time").isNull());
        assertEquals(-70.0, co.get("lat").get("min").asDouble());
        assertFalse(co.has("new_das_field"));
    }

    @Test
    public void testNullTimeAndAreaAreKept() throws Exception {
        // Argo BGC: no file has time or a box. The portal hides both filters on null, so ogcapi
        // must keep the nulls, not drop the fields.
        JsonNode body = fetch("2223b7f2-4bac-4ff1-9b1e-aae9ac58deef", """
                {
                  "original_netcdfs": {
                    "uuid": "2223b7f2-4bac-4ff1-9b1e-aae9ac58deef",
                    "dname": "original_netcdfs",
                    "lat": null,
                    "lng": null,
                    "depth": null,
                    "type": "data_index",
                    "time": null
                  }
                }
                """);

        JsonNode original = body.get("original_netcdfs");
        assertTrue(original.has("time") && original.get("time").isNull());
        assertTrue(original.has("lat") && original.get("lat").isNull());
        assertTrue(original.has("lng") && original.get("lng").isNull());
    }
}
