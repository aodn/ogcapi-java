package au.org.aodn.ogcapi.server.core.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import java.util.Map;

@Data
@NoArgsConstructor
public class DatasetMetadata {

    // Allows Jackson to deserialize the root JSON object directly into this wrapper class
    @JsonValue
    private Map<String, DatasetInfo> datasets;

    @JsonCreator
    public DatasetMetadata(Map<String, DatasetInfo> datasets) {
        this.datasets = datasets;
    }

    // One key of a collection, as DAS returns it. Null fields are kept, so the portal gets the
    // same JSON as DAS. The app mapper drops nulls, but on the original_netcdfs key a null time,
    // lat or lng means no file in the collection has it, and the portal hides that filter.
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public static class DatasetInfo {
        private String uuid;
        private String dname;
        private CoordinateBounds lat;
        private CoordinateBounds lng;
        private DepthBounds depth;
        // cloud_optimised or data_index
        private String type;
        // Always null on cloud optimised keys
        private TimeRange time;
    }

    // Earliest and latest day of the files, as YYYYMMDD numbers, for example 20150707
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TimeRange {
        @JsonProperty("min_date")
        private Integer minDate;
        @JsonProperty("max_date")
        private Integer maxDate;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CoordinateBounds {
        private Double min;
        private Double max;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DepthBounds {
        private Double min;
        private Double max;
        private String unit;
    }
}
