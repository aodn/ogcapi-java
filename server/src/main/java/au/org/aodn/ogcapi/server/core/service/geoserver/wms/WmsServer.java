package au.org.aodn.ogcapi.server.core.service.geoserver.wms;

import au.org.aodn.ogcapi.server.core.exception.GeoserverFieldsNotFoundException;
import au.org.aodn.ogcapi.server.core.exception.GeoserverLayersNotFoundException;
import au.org.aodn.stac.model.StacCollectionModel;
import au.org.aodn.stac.model.LinkModel;
import au.org.aodn.ogcapi.server.core.model.ogc.FeatureRequest;
import au.org.aodn.ogcapi.server.core.model.ogc.wfs.WfsField;
import au.org.aodn.ogcapi.server.core.model.ogc.wfs.WfsFields;
import au.org.aodn.ogcapi.server.core.model.ogc.wms.*;
import au.org.aodn.ogcapi.server.core.service.ElasticSearchBase;
import au.org.aodn.ogcapi.server.core.service.Search;
import au.org.aodn.ogcapi.server.core.service.geoserver.wfs.WfsServer;
import au.org.aodn.ogcapi.server.core.util.RestTemplateUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.*;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponents;
import org.springframework.web.util.UriComponentsBuilder;

import java.math.BigDecimal;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static au.org.aodn.ogcapi.server.core.configuration.CacheConfig.CACHE_WMS_MAP_TILE;
import static au.org.aodn.ogcapi.server.core.configuration.CacheConfig.GET_CAPABILITIES_WMS_LAYERS;
import static au.org.aodn.ogcapi.server.core.service.geoserver.wms.WmsDefaultParam.WMS_LINK_MARKER;
import static au.org.aodn.ogcapi.server.core.util.GeoserverUtils.*;

@Slf4j
public class WmsServer {
    // Max chars of a geoserver response body we put in the log
    protected static final int LOG_BODY_LIMIT = 2000;
    // The inside of the html body tag, ignore case and allow new lines
    protected static final Pattern HTML_BODY = Pattern.compile("<body(?:\\s[^>]*)?>(.*?)</body>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    protected static final Pattern HTML_COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);

    protected final XmlMapper xmlMapper;

    @Autowired
    protected RestTemplate restTemplate;

    @Autowired
    protected RestTemplateUtils restTemplateUtils;

    @Autowired
    protected WmsDefaultParam wmsDefaultParam;

    @Autowired
    protected ObjectMapper objectMapper;

    @Lazy
    @Autowired
    protected WmsServer self;

    protected final HttpEntity<?> pretendUserEntity;
    protected WfsServer wfsServer;
    protected Search search;

    public WmsServer(Search search, WfsServer wfsServer, HttpEntity<?> entity) {
        xmlMapper = new XmlMapper();
        xmlMapper.registerModule(new JavaTimeModule()); // Add JavaTimeModule
        xmlMapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

        this.pretendUserEntity = entity;
        this.wfsServer = wfsServer;
        this.search = search;
    }

    /**
     * This function is used to append the CQL filter to the geonetwork query, it will guess the correct dataTime field by
     * some logic, so that if user select filter by range, it works. In case of issue please debug the logic as we are
     * dealing with different non-standard name
     *
     * @param uuid    - The uuid of metadata
     * @param request - The request object to the map
     * @return - The CQL combined the wfs cql and the dateTime query.
     */
    protected String createCQLFilter(String uuid, FeatureRequest request) {
        String cql = "";

        // If the metadata record have wfs url query, we will use it and analysis it and extract the CQL part if exist
        Optional<String> wfsUrl = wfsServer.getFeatureServerUrlByTitleOrQueryParam(uuid, request.getLayerName());
        if (wfsUrl.isPresent()) {
            UriComponents wfsUrlComponents = UriComponentsBuilder.fromUriString(wfsUrl.get()).build();
            // Extract the CQL if existing in the WFS, we need to apply it to the WMS as well
            if (wfsUrlComponents.getQueryParams().get("cql_filter") != null) {
                cql = wfsUrlComponents.getQueryParams().get("cql_filter").get(0);
            } else if (wfsUrlComponents.getQueryParams().get("CQL_FILTER") != null) {
                cql = wfsUrlComponents.getQueryParams().get("CQL_FILTER").get(0);
            }
        }

        if (request.getDatetime() != null) {
            // Special handle for date time field, the field name will be diff across dataset. So we need
            // to look it up
            try {
                List<WfsFields> wfsFieldModels = this.getWMSFields(uuid, request);
                // Flatten all fields from all WFSFieldModels
                List<WfsField> allFields = wfsFieldModels.stream()
                        .filter(m -> m.getFields() != null)
                        .flatMap(m -> m.getFields().stream())
                        .toList();

                List<WfsField> target = allFields.stream()
                        .filter(value -> "dateTime".equalsIgnoreCase(value.getType()))
                        .toList();

                if (!target.isEmpty()) {

                    List<WfsField> range;
                    if (target.size() > 2) {
                        // Try to find possible fields where it contains start end min max
                        range = target.stream()
                                .filter(v -> Stream.of("start", "end", "min", "max").anyMatch(k -> v.getName().contains(k)))
                                .toList();

                        if (range.size() == 2) {
                            // Due to no standard name, we try our best to guess if 2 dateTime field, range mean we found start/end date
                            String[] d = request.getDatetime().split("/");
                            String guess1 = range.get(0).getName();
                            String guess2 = range.get(1).getName();

                            if ((guess1.contains("start") || guess1.contains("min")) && (guess2.contains("end") || guess2.contains("max"))) {
                                String timeCql = String.format("CQL_FILTER=%s >= %s AND %s <= %s", guess1, d[0], guess2, d[1]);
                                return "".equalsIgnoreCase(cql) ? timeCql : timeCql + " AND " + cql;
                            }
                            if ((guess2.contains("start") || guess2.contains("min")) && (guess1.contains("end") || guess1.contains("max"))) {
                                String timeCql = String.format("CQL_FILTER=%s >= %s AND %s <= %s", guess2, d[0], guess2, d[1]);
                                return "".equalsIgnoreCase(cql) ? timeCql : timeCql + " AND " + cql;
                            }
                            return "".equalsIgnoreCase(cql) ? "" : cql;
                        } else {
                            // There are more than 1 dateTime field, it is not range type, so we try to guess the individual one
                            // based on some common name. Add more if needed
                            List<WfsField> individual = target.stream()
                                    .filter(v -> Stream.of("juld", "time").anyMatch(k -> v.getName().equalsIgnoreCase(k)))
                                    .toList();

                            if (individual.size() == 1) {
                                log.debug("Map datetime field to name to [{}]", individual.get(0).getName());
                                String timeCql = String.format("CQL_FILTER=%s DURING %s", individual.get(0).getName(), request.getDatetime());
                                return "".equalsIgnoreCase(cql) ? timeCql : timeCql + " AND " + cql;
                            }
                        }
                    } else if (target.size() == 1) {
                        log.debug("Map datetime field to name to the only dateTime field [{}]", target.get(0).getName());
                        String timeCql = String.format("CQL_FILTER=%s DURING %s", target.get(0).getName(), request.getDatetime());
                        return "".equalsIgnoreCase(cql) ? timeCql : timeCql + " AND " + cql;
                    }
                }
                log.warn("No date time field found for uuid {}, result will not be bounded by date time even specified", uuid);
            } catch (GeoserverFieldsNotFoundException dfnf) {
                // Without field, we cannot create a valid CQL filte targeting a dateTime, so just return existing CQL if exist
            }
        }
        return "".equalsIgnoreCase(cql) ? "" : String.format("CQL_FILTER=%s", cql);
    }

    /**
     * Create the full WMS url to fetch the tiles image
     *
     * @param url     - The url from the metadata, it may point to the wms server only without specifying the remain details, this function will do a smart lookup
     * @param uuid    - The UUID of the metadata which use to find the WFS links
     * @param request - The request like bbox and other param say datetime, layerName (where layerName is not reliable and need lookup internally)
     * @return - The final URl to do the query
     */
    protected List<String> createMapQueryUrl(String url, String uuid, FeatureRequest request) {
        try {
            UriComponents components = UriComponentsBuilder.fromUriString(url).build();
            if (components.getPath() != null) {
                // Now depends on the service, we need to have different arguments
                List<String> pathSegments = components.getPathSegments();
                if (!pathSegments.isEmpty()) {
                    Map<String, String> param = new HashMap<>();

                    if (pathSegments.get(pathSegments.size() - 1).equalsIgnoreCase("wms")) {
                        param.putAll(wmsDefaultParam.getWms());
                    } else if (pathSegments.get(pathSegments.size() - 1).equalsIgnoreCase("ncwms")) {
                        param.putAll(wmsDefaultParam.getNcwms());
                        if (request.getDatetime() != null) {
                            param.put("TIME", request.getDatetime());
                        }
                    }

                    // In case url contains CQL
                    components.getQueryParams().entrySet().stream()
                            .filter(entry -> "CQL_FILTER".equalsIgnoreCase(entry.getKey()))
                            .findFirst()
                            .map(entry -> entry.getValue().get(0)).ifPresent(cql -> param.put("CQL_FILTER", URLDecoder.decode(cql, StandardCharsets.UTF_8)));

                    // Now we add the missing argument from the request
                    param.put("LAYERS", request.getLayerName());
                    param.put("BBOX", request.getBbox().stream().map(BigDecimal::toString).collect(Collectors.joining(",")));

                    List<String> urls = new ArrayList<>();
                    UriComponentsBuilder builder = UriComponentsBuilder
                            .newInstance()
                            .scheme("https")
                            .port(components.getPort())
                            .host(components.getHost())
                            .path(components.getPath());

                    param.forEach((key, value) -> {
                        if (value != null) {
                            builder.queryParam(key, value);
                        }
                    });
                    if (pathSegments.get(pathSegments.size() - 1).equalsIgnoreCase("ncwms")) {
                        // ncWMS (including GeoServer extension) does not support CQL_FILTER.
                        // It focuses on NetCDF gridded data with parameters like TIME, ELEVATION, COLORSCALERANGE,
                        // STYLES (palettes), NUMCOLORBANDS. CQL_FILTER is a GeoServer vendor parameter for vector
                        // filtering, not implemented in ncWMS. So we only add CQL if it is WMS
                        String target = builder.build().toUriString();
                        log.debug("Url to ncWms geoserver {}", target);
                        urls.add(target);
                    } else {
                        // Cannot set cql in param as it contains value like "/" which is not allow in UriComponent checks
                        // but server must use "/" in param and cannot encode it to %2F, so to avoid exception in the
                        // build() call, we append the cql after the construction.
                        String target = String.join("&", builder.build().toUriString(), createCQLFilter(uuid, request));
                        log.debug("Map url to wms geoserver {}", target);
                        urls.add(target);
                    }

                    return urls;
                }
            }
        } catch (Exception e) {
            log.error("URL syntax error {}", url, e);
        }
        return null;
    }

    protected List<String> createMapDescribeUrl(String url, String uuid, FeatureRequest request) {
        try {
            UriComponents components = UriComponentsBuilder.fromUriString(url).build();
            if (components.getPath() != null) {
                // Now depends on the service, we need to have different arguments
                List<String> pathSegments = components.getPathSegments();
                if (!pathSegments.isEmpty()) {
                    Map<String, String> param = new HashMap<>(wmsDefaultParam.getDescLayer());

                    // Now we add the missing argument from the request
                    param.put("LAYERS", request.getLayerName());

                    List<String> urls = new ArrayList<>();
                    UriComponentsBuilder builder = UriComponentsBuilder
                            .newInstance()
                            .scheme(components.getScheme())
                            .port(components.getPort())
                            .host(components.getHost())
                            .path(components.getPath());

                    param.forEach((key, value) -> {
                        if (value != null) {
                            builder.queryParam(key, value);
                        }
                    });
                    String target = builder.build().toUriString();
                    log.debug("Url to wms geoserver for describe layer {}", target);
                    urls.add(target);

                    if (pathSegments.get(pathSegments.size() - 1).equalsIgnoreCase("ncwms") && request.getLayerName() != null && request.getLayerName().contains("/")) {
                        // Special handle for ncwms, the layer name may be incorrect with /xxx suffix
                        // for example srs_ghrsst_l4_gamssa_url/analysed_sst, we need to remove the /xxxx
                        // Generate more url to test which one works
                        String[] s = request.getLayerName().split("/");
                        FeatureRequest fixed = FeatureRequest.builder().layerName(s[0]).build();
                        urls.addAll(createMapDescribeUrl(url, uuid, fixed));
                    }
                    return urls;
                }
            }
        } catch (Exception e) {
            log.error("URL syntax error {}", url, e);
        }
        return null;
    }

    /**
     * Some URL provided will miss the workspace in url event the layername is xxx:yyy where xxx is workspace
     * it is a typo in the metadata but manual fix will be very time consuming, so we can safely assume rewrite
     * the URL will work as it is a geoserver standard.
     *
     * @param url     - URl that may or may not missing the work space
     * @param request - Request that contains layer name
     * @return - A rewrite URL or original URL depends on logic
     */
    // TODO: get wms link by uuid and extract layername for workspace
    protected static String rewriteUrlWithWorkSpace(String url, FeatureRequest request) {
        if (request.getLayerName() != null && request.getLayerName().contains(":")) {
            String workspace = request.getLayerName().split(":")[0];
            UriComponents components = UriComponentsBuilder.fromUriString(url).build();

            String workspacePatternInURL = String.format("/%s/", workspace);
            if (components.getPath() != null && !components.getPath().contains(workspacePatternInURL)) {
                // Need rewrite, get a writable list
                List<String> segments = new ArrayList<>(components.getPathSegments());
                segments.add(segments.size() - 1, workspace);

                return UriComponentsBuilder.newInstance()
                        .scheme(components.getScheme())
                        .host(components.getHost())
                        .path("/" + String.join("/", segments))
                        .queryParams(components.getQueryParams())
                        .build()
                        .toUriString();
            }
        }

        return url;
    }

    /**
     * Create the URL to WMS to get the map feature, in this case it will be the content of the popup when you click
     * the map.
     *
     * @param url     - URL to WMS
     * @param uuid    - UUID of record
     * @param request - Feature requested
     * @return - List of URL point to the wms queuing map features
     */
    protected List<String> createMapFeatureQueryUrl(String url, String uuid, FeatureRequest request) {
        try {
            UriComponents components = UriComponentsBuilder.fromUriString(url).build();
            if (components.getPath() != null) {
                // Now depends on the service, we need to have different arguments
                List<String> pathSegments = components.getPathSegments();
                if (!pathSegments.isEmpty()) {
                    Map<String, String> param = new HashMap<>();

                    if (pathSegments.get(pathSegments.size() - 1).equalsIgnoreCase("wms")) {
                        param.putAll(wmsDefaultParam.getWfs());
                    } else if (pathSegments.get(pathSegments.size() - 1).equalsIgnoreCase("ncwms")) {
                        param.putAll(wmsDefaultParam.getNcwfs());
                    }

                    // Now we add the missing argument from the request
                    param.put("LAYERS", request.getLayerName());
                    param.put("QUERY_LAYERS", request.getLayerName());
                    param.put("WIDTH", request.getWidth().toString());
                    param.put("HEIGHT", request.getHeight().toString());
                    param.put("X", request.getX().toString());
                    param.put("Y", request.getY().toString());
                    param.put("I", request.getX().toString());  // Same as X but some later protocol use I
                    param.put("J", request.getY().toString());  // Same as Y but some later protocol use J
                    param.put("BBOX", request.getBbox().stream().map(BigDecimal::toString).collect(Collectors.joining(",")));

                    List<String> urls = new ArrayList<>();
                    UriComponentsBuilder builder = UriComponentsBuilder
                            .newInstance()
                            .scheme(components.getScheme())
                            .port(components.getPort())
                            .host(components.getHost())
                            .path(components.getPath());

                    param.forEach((key, value) -> {
                        if (value != null) {
                            builder.queryParam(key, value);
                        }
                    });
                    String target = builder.build().toUriString();
                    log.debug("Url to wfs geoserver {}", target);
                    urls.add(target);

                    return urls;
                }
            }
        } catch (Exception e) {
            log.error("URL syntax error {}", url, e);
        }
        return null;
    }
    /**
     * Find the wms server url from the metadata based on uuid, this for sure we will not redirect call to some
     * unknown place because we pass the url from argument
     *
     * @param collectionId - The uuid
     * @param request      - Filter result based on the request layername, if null return all layer of the collection
     * @return - The wms server link.
     */
    protected List<LinkModel> getMapServerUrl(String collectionId, FeatureRequest request) {
        // Get the record contains the map feature, given one uuid , 1 result expected
        ElasticSearchBase.SearchResult<StacCollectionModel> result = search.searchCollections(collectionId);
        if (result != null && result.getCollections() != null && !result.getCollections().isEmpty()) {
            StacCollectionModel model = result.getCollections().get(0);

            // Filter WMS links by ai:group marker, falling back to rel="wms"
            List<LinkModel> wmsLinks = model.getLinks()
                    .stream()
                    .filter(isWmsLink(WMS_LINK_MARKER))
                    .toList();

            if (wmsLinks.isEmpty()) {
                log.warn("No WMS links found for collectionId: {}", collectionId);
                return wmsLinks;
            }

            String layerName = request != null ? request.getLayerName() : null;
            if (layerName != null && !layerName.isEmpty()) {
                // If layer name provided, try to match by layer name
                List<LinkModel> matchedUrl = wmsLinks.stream()
                        .filter(link -> link.getTitle() != null && link.getTitle().equalsIgnoreCase(layerName))
                        .toList();

                if (!matchedUrl.isEmpty()) {
                    log.debug("Found WMS link matching layer name: '{}'", layerName);
                    return matchedUrl;
                }
            }

            // Fallback: return the first WMS link
            log.debug("No layer name provided, return all layer of {}", collectionId);
            return wmsLinks;
        }
        return Collections.emptyList();
    }
    /**
     *
     * @param collectionId - collection id
     * @param request - feature request
     * @return feature info response
     * @throws JsonProcessingException - json processing exception
     * @throws URISyntaxException - uri syntax exception
     */
    public FeatureInfoResponse getMapFeatures(String collectionId, FeatureRequest request) throws JsonProcessingException, URISyntaxException {

        if (request == null || request.getLayerName() == null || request.getLayerName().isEmpty()) {
            log.warn("GetFeatureInfo missing layername for uuid {}", collectionId);
            return null;
        }

        List<LinkModel> mapServerUrls = getMapServerUrl(collectionId, request);

        if (mapServerUrls.isEmpty()) {
            log.warn("GetFeatureInfo no wms server url for uuid {} layer {}", collectionId, request.getLayerName());
            return null;
        }
        // Given layer name, we should get 1 value in list
        String wmsUrl = mapServerUrls.get(0).getHref();
        List<String> urls = createMapFeatureQueryUrl(wmsUrl, collectionId, request);

        if (urls == null || urls.isEmpty()) {
            log.warn("GetFeatureInfo cannot build query url from {} for uuid {} layer {}", wmsUrl, collectionId, request.getLayerName());
            return null;
        }

        log.debug("GetFeatureInfo request uuid {} layer {} x {} y {} width {} height {} bbox {}",
                collectionId, request.getLayerName(), request.getX(), request.getY(),
                request.getWidth(), request.getHeight(), request.getBbox());

        // Try one by one, we exit when any works
        for (String url : urls) {
            log.debug("GetFeatureInfo call geoserver {}", url);
            ResponseEntity<String> response = restTemplateUtils.handleRedirect(url, restTemplate.exchange(url, HttpMethod.GET, pretendUserEntity, String.class), String.class, pretendUserEntity);
            String body = response.getBody();

            log.debug("GetFeatureInfo response status {} content-type {} body length {}",
                    response.getStatusCode(), response.getHeaders().getContentType(),
                    body == null ? 0 : body.length());
            log.debug("GetFeatureInfo response body {}", truncateForLog(body));

            if (response.getStatusCode().is2xxSuccessful()) {
                // Now try to unify the return
                if (MediaType.TEXT_HTML.isCompatibleWith(response.getHeaders().getContentType())) {
                    // Some source strangely encode the html tags
                    String html = HtmlUtils.htmlUnescape(body == null ? "" : body);
                    if (!hasBodyContent(html)) {
                        // Empty body means no feature at this point, try another url
                        log.debug("GetFeatureInfo html body is empty, skip url {}", url);
                    } else if (html.contains("class=\"feature\"") || html.contains("class=\"featureInfo\"")) {
                        // Default geoserver template, it only prints these classes when it finds a feature
                        log.debug("GetFeatureInfo html has default feature marker, return it to caller");
                        return FeatureInfoResponse.builder()
                                .html(html)
                                .build();
                    } else if (hasJsonFeature(url)) {
                        // Custom template, the html alone cannot tell if a feature is found, so we ask json
                        log.debug("GetFeatureInfo custom html confirmed by json, return it to caller");
                        return FeatureInfoResponse.builder()
                                .html(html)
                                .build();
                    } else {
                        log.debug("GetFeatureInfo custom html but json has no feature, skip url {}", url);
                    }
                } else if (isXml(response.getHeaders().getContentType())) {
                    FeatureInfoResponse r = xmlMapper.readValue(body, FeatureInfoResponse.class);
                    flattenFeatures(r);
                    //  give another url a chance
                    if (r.getFeatureInfo() != null && !r.getFeatureInfo().isEmpty()) {
                        log.debug("GetFeatureInfo xml parsed {} feature(s), return it to caller", r.getFeatureInfo().size());
                        return r;
                    }
                    log.debug("GetFeatureInfo xml has no FeatureInfo element, skip url {}", url);
                } else {
                    log.warn("GetFeatureInfo unexpected content-type {} from {}", response.getHeaders().getContentType(), url);
                }
            } else {
                log.warn("GetFeatureInfo failed with status {} from {}", response.getStatusCode(), url);
            }
        }

        log.warn("GetFeatureInfo no usable response for uuid {} layer {}, caller gets empty body", collectionId, request.getLayerName());
        return null;
    }

    /**
     * Check if the html has something inside the body tag. Geoserver answers an empty body when there is
     * no feature at the point. If there is no body tag, check the whole html.
     *
     * @param html - The html answer, can be null
     * @return - True if the body has anything other than space or html comment
     */
    protected static boolean hasBodyContent(String html) {
        if (html == null) {
            return false;
        }
        Matcher matcher = HTML_BODY.matcher(html);
        String content = matcher.find() ? matcher.group(1) : html;
        return !HTML_COMMENT.matcher(content).replaceAll("").isBlank();
    }

    /**
     * Ask the same GetFeatureInfo again in json to see if there is a feature at the point. We need it when
     * the html comes from a custom template, because some custom template prints a title even with no feature.
     *
     * @param htmlUrl - The GetFeatureInfo url that answered html
     * @return - True if the json answer has at least one feature, false on any error
     */
    protected boolean hasJsonFeature(String htmlUrl) {
        // We only need to know if there is one feature, so ask for one
        String jsonUrl = UriComponentsBuilder.fromUriString(htmlUrl)
                .replaceQueryParam("INFO_FORMAT", MediaType.APPLICATION_JSON_VALUE)
                .replaceQueryParam("FEATURE_COUNT", 1)
                .build()
                .toUriString();

        log.debug("GetFeatureInfo check feature with json {}", jsonUrl);
        try {
            ResponseEntity<String> response = restTemplateUtils.handleRedirect(jsonUrl, restTemplate.exchange(jsonUrl, HttpMethod.GET, pretendUserEntity, String.class), String.class, pretendUserEntity);
            if (response != null && response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                JsonNode features = objectMapper.readTree(response.getBody()).path("features");
                return features.isArray() && !features.isEmpty();
            }
            log.debug("GetFeatureInfo json check got no usable answer from {}", jsonUrl);
        } catch (RestClientException | JsonProcessingException | URISyntaxException e) {
            log.warn("GetFeatureInfo json check failed for {}, {}", jsonUrl, e.getMessage());
        }
        return false;
    }

    /**
     * Check if the content type is some flavour of xml. Geoserver wms answer text/html, but ncwms answer
     * text/xml, and some server answer application/xml, so we need to accept all of them.
     *
     * @param contentType - The content type from the response header, can be null
     * @return - True if we can parse the body as xml
     */
    protected static boolean isXml(MediaType contentType) {
        if (contentType == null) {
            return false;
        }
        return MediaType.APPLICATION_XML.isCompatibleWith(contentType)
                || MediaType.TEXT_XML.isCompatibleWith(contentType)
                || contentType.getSubtype().endsWith("+xml");
    }

    /**
     * ncWMS nest the FeatureInfo inside a Feature element, one Feature per layer. Move them up to the top
     * level list so the response looks the same no matter which server answered.
     *
     * @param response - The parsed response, changed in place
     */
    protected static void flattenFeatures(FeatureInfoResponse response) {
        if (response.getFeatureInfo() != null && !response.getFeatureInfo().isEmpty()) {
            return;
        }
        if (response.getFeature() == null) {
            return;
        }
        response.setFeatureInfo(
                response.getFeature()
                        .stream()
                        .filter(f -> f.getFeatureInfo() != null)
                        .flatMap(f -> f.getFeatureInfo().stream())
                        .toList());
    }

    /**
     * Cut a response body down to a size that is safe to put in the log.
     *
     * @param body - The raw response body, can be null
     * @return - The body, cut at 2000 chars
     */
    protected static String truncateForLog(String body) {
        if (body == null) {
            return null;
        }
        return body.length() <= LOG_BODY_LIMIT ? body : body.substring(0, LOG_BODY_LIMIT) + "... [truncated]";
    }

    /**
     * Get the wms image/png tile
     *
     * @param collectionId - The uuid
     * @param request      - The request param
     * @return - Must use byte[] to allow cache to disk
     * @throws URISyntaxException - Not expected
     */
    @Cacheable(value = CACHE_WMS_MAP_TILE)
    public byte[] getMapTile(String collectionId, FeatureRequest request) throws URISyntaxException {

        if (request == null || request.getLayerName() == null || request.getLayerName().isEmpty()) {
            throw new IllegalArgumentException("Missing layername for uuid " + collectionId);
        }

        log.debug("Geoserver tile request for uuid {} request -> {}", collectionId, request);
        List<LinkModel> mapServerUrls = getMapServerUrl(collectionId, request);

        if (!mapServerUrls.isEmpty()) {
            // With layer name, we should get 1 value in list
            List<String> urls = createMapQueryUrl(mapServerUrls.get(0).getHref(), collectionId, request);

            // Try one by one, we exit when any works
            for (String url : urls) {
                log.debug("map tile request for layer name {} url {} ", request.getLayerName(), url);
                ResponseEntity<byte[]> response = restTemplateUtils.handleRedirect(url, restTemplate.exchange(url, HttpMethod.GET, pretendUserEntity, byte[].class), byte[].class, pretendUserEntity);
                if (response.getStatusCode().is2xxSuccessful()) {
                    if (response.getHeaders().getContentType() != null && response.getHeaders().getContentType().isCompatibleWith(MediaType.IMAGE_PNG)) {
                        return response.getBody();
                    } else {
                        // Something wrong from the server likely syntax error
                        throw new URISyntaxException(response.getBody() != null ? new String(response.getBody(), StandardCharsets.UTF_8) : "", url);
                    }
                }
            }
        }
        return null;
    }

    /**
     * Get the WMS GetLegendGraphic image (image/png) for a layer.
     *
     * @param collectionId - The uuid
     * @param request      - The request param, layer name is used
     * @return - The legend png bytes, or null if none could be produced
     * @throws URISyntaxException - Not expected
     */
    public byte[] getLegend(String collectionId, FeatureRequest request) throws URISyntaxException {

        if (request == null || request.getLayerName() == null || request.getLayerName().isEmpty()) {
            throw new IllegalArgumentException("Missing layername for uuid " + collectionId);
        }

        log.debug("legend request for uuid {} layername {}", collectionId, request.getLayerName());
        List<LinkModel> mapServerUrls = getMapServerUrl(collectionId, request);

        if (!mapServerUrls.isEmpty()) {
            // createLegendUrl validates the user-supplied layer name (SSRF guard) and
            // returns null when it is unsafe.
            // With layer name, we should get 1 value in list
            String url = createLegendUrl(mapServerUrls.get(0).getHref(), request);
            if (url != null) {
                log.debug("legend request for layer name {} url {} ", request.getLayerName(), url);
                ResponseEntity<byte[]> response = restTemplateUtils.handleRedirect(url, restTemplate.exchange(url, HttpMethod.GET, pretendUserEntity, byte[].class), byte[].class, pretendUserEntity);
                // Unlike getMapTile, a non-image response here just means the layer has
                // no legend (e.g. ncWMS), so return null (-> 404) rather than throwing.
                if (response.getStatusCode().is2xxSuccessful()
                        && response.getHeaders().getContentType() != null
                        && response.getHeaders().getContentType().getType().equals("image")) {
                    return response.getBody();
                }
            }
        }
        return null;
    }

    /**
     * Build a GetLegendGraphic url against the same host/path as the layer's WMS server.
     *
     * @param url     - The WMS server url from the collection link
     * @param request - The request, layer name is used as the LAYER param
     * @return - The legend url, or null on syntax error
     */
    protected String createLegendUrl(String url, FeatureRequest request) {
        String layerName = request.getLayerName();
        // SSRF guard: the layer name is the only user-supplied part of the URL, so
        // restrict it to safe WMS characters and use this validated value below.
        if (layerName == null || !layerName.matches("[A-Za-z0-9_:/.\\-]+")) {
            return null;
        }
        try {
            UriComponents components = UriComponentsBuilder.fromUriString(url).build();
            if (components.getPath() != null) {
                Map<String, String> param = new HashMap<>(wmsDefaultParam.getLegend());
                // GetLegendGraphic uses LAYER (singular), unlike GetMap's LAYERS
                param.put("LAYER", layerName);

                UriComponentsBuilder builder = UriComponentsBuilder
                        .newInstance()
                        .scheme("https")   // hardcode https to avoid a redirect, as elsewhere
                        .port(components.getPort())
                        .host(components.getHost())
                        .path(components.getPath());

                param.forEach((key, value) -> {
                    if (value != null) {
                        builder.queryParam(key, value);
                    }
                });
                return builder.build().toUriString();
            }
        } catch (Exception e) {
            log.error("URL syntax error {}", url, e);
        }
        return null;
    }

    /**
     * Query by using WMS's DescriberLayer function to find out the associated WFS layer and fields
     *
     * @param collectionId - The uuid
     * @param request      - The request containing layer name
     * @return - DescribeLayerResponse containing the layer and associated wfs info, this is used to find the real layer name and wfs server url for the field query
     */
    public DescribeLayerResponse describeLayer(String collectionId, FeatureRequest request) {
        if (request == null || request.getLayerName() == null || request.getLayerName().isEmpty()) {
            throw new IllegalArgumentException("Missing layername for uuid " + collectionId);
        }
        List<LinkModel> mapServerUrls = getMapServerUrl(collectionId, request);

        if (!mapServerUrls.isEmpty()) {
            // With layer name, we should get 1 value in list
            List<String> urls = createMapDescribeUrl(mapServerUrls.get(0).getHref(), collectionId, request);
            // Try one by one, we exit when any works
            for (String url : urls) {
                try {
                    ResponseEntity<String> response = restTemplateUtils.handleRedirect(url, restTemplate.exchange(url, HttpMethod.GET, pretendUserEntity, String.class), String.class, pretendUserEntity);
                    if (response.getStatusCode().is2xxSuccessful()) {
                        DescribeLayerResponse layer = xmlMapper.readValue(response.getBody(), DescribeLayerResponse.class);
                        if (layer.getLayerDescription() != null) {
                            return layer;
                        }
                    }
                } catch (RestClientException | URISyntaxException | JsonProcessingException pe) {
                    log.debug("Exception ignored it as we will retry, failed url {}", url, pe);
                }
            }
            // All URLs tried, none worked
            log.debug("No describe layer is found after trying all URLs for collectionId: {}", collectionId);
            throw new GeoserverFieldsNotFoundException("No describe layer found for uuid " + collectionId);
        }
        return null;
    }

    public WfsServer.WfsFeatureRequest createRequestFromLayerName(String collectionId, String layerName) {
        FeatureRequest layerRequest = FeatureRequest.builder().layerName(layerName).build();

        DescribeLayerResponse response = this.describeLayer(collectionId, layerRequest);
        if(response != null && response.getLayerDescription() != null) {
            return WfsServer.WfsFeatureRequest.builder()
                    .layerName(response.getLayerDescription().getQuery().getTypeName())
                    .server(response.getLayerDescription().getWfs())
                    .build();
        }
        else {
            return WfsServer.WfsFeatureRequest.builder()
                    .layerName(layerName)
                    .build();
        }
    }
    /**
     * Fetch fields for a single layer using WFS.getDownloadableFields
     *
     * @param collectionId - The uuid of the metadata
     * @param layerName    - The layer name to fetch fields for
     * @return - WFSFieldModel containing typename and fields, or null if not found
     */
    protected WfsFields fetchFieldsForLayer(String collectionId, String layerName) {

        WfsServer.WfsFeatureRequest request = createRequestFromLayerName(collectionId, layerName);
        return wfsServer.getDownloadableFields(collectionId, request);
    }

    /**
     * Query by using WMS's DescriberLayer function to find out the associated WFS layer and fields
     *
     * @param collectionId - The uuid of the metadata that hold this WMS link
     * @param request      - Request item for this WMS layer, usually layer name
     * @return - List of WFSFieldModel containing typename and fields for each WMS layer
     */
    public List<WfsFields> getWMSFields(String collectionId, FeatureRequest request) {
        List<WfsFields> wmsFields = new ArrayList<>();

        List<String> layerNamesToProcess = new ArrayList<>();
        // If layer name is provided, use it directly
        // No layer name provided, get fields for all layer from collection WMS links
        if (request.getLayerName() != null && !request.getLayerName().isEmpty()) {
            layerNamesToProcess.add(request.getLayerName());
        } else {
            log.debug("No layer name provided in request, get fields for all WMS links");
            List<LinkModel> wmsLinks = this.getWmsLinks(collectionId);
            for (LinkModel wmsLink : wmsLinks) {
                extractLayernameOrTypenameFromLink(wmsLink).ifPresent(layerNamesToProcess::add);
            }
        }

        // Fetch fields for each layer name
        for (String layerName : layerNamesToProcess) {
            WfsFields fieldModel = fetchFieldsForLayer(collectionId, layerName);
            if (fieldModel != null) {
                wmsFields.add(fieldModel);
            }
        }

        if (wmsFields.isEmpty()) {
            throw new GeoserverFieldsNotFoundException("No fields found for uuid " + collectionId);
        }

        return wmsFields;
    }

    /**
     * Fetch raw layers from WMS GetCapabilities - cached by URL, that is query all layer supported by this WMS server.
     * This allows multiple collections sharing the same WMS server to use cached results
     *
     * @param wmsServerUrl - The WMS server base URL
     * @return - List of all LayerInfo objects from GetCapabilities (unfiltered)
     */
    @Cacheable(value = GET_CAPABILITIES_WMS_LAYERS)
    public List<LayerInfo> fetchCapabilitiesLayersByUrl(String wmsServerUrl) {
        try {
            // Parse the base URL to construct GetCapabilities request
            UriComponents components = UriComponentsBuilder.fromUriString(wmsServerUrl).build();

            // Build GetCapabilities URL
            UriComponentsBuilder builder = UriComponentsBuilder
                    .newInstance()
                    .scheme("https")        // hardcode to be https to avoid redirect
                    .port(components.getPort())
                    .host(components.getHost())
                    .path(components.getPath() != null ? components.getPath() : "/geoserver/ows")
                    .queryParam("service", "wms")
                    .queryParam("request", "GetCapabilities");

            String url = builder.build().toUriString();
            log.debug("GetCapabilities URL: {}", url);

            // Make the HTTPS call
            ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.GET, pretendUserEntity, String.class);

            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                // Parse XML response
                GetCapabilitiesResponse capabilitiesResponse = xmlMapper.readValue(
                        response.getBody(),
                        GetCapabilitiesResponse.class
                );

                // Extract all layers
                if (capabilitiesResponse != null
                        && capabilitiesResponse.getCapability() != null
                        && capabilitiesResponse.getCapability().getRootLayer() != null
                        && capabilitiesResponse.getCapability().getRootLayer().getLayers() != null) {

                    List<LayerInfo> rootLayers = capabilitiesResponse.getCapability()
                            .getRootLayer()
                            .getLayers();

                    // WMS layers are hierarchical - flatten the tree and keep only
                    // layers that have a <Name> (container layers without a name are
                    // not individually requestable).
                    List<LayerInfo> layers = new ArrayList<>();
                    flattenLayers(rootLayers, layers);

                    log.info("Fetched and cached {} get-capabilities layers for {}", layers.size(), wmsServerUrl);
                    return layers;
                }
            }
        } catch (RestClientException | JsonProcessingException e) {
            log.error("Error fetching GetCapabilities for URL: {}", wmsServerUrl, e);
            throw new RuntimeException(e);
        }

        return Collections.emptyList();
    }

    /**
     * Recursively flatten the hierarchical WMS layer tree into a flat list,
     * keeping only layers that have a non-blank {@code <Name>} (named layers are
     * the ones individually requestable; unnamed layers are grouping containers).
     *
     * @param layers - Layers at the current level (may be null)
     * @param out    - Accumulator receiving all named layers in the tree
     */
    protected void flattenLayers(List<LayerInfo> layers, List<LayerInfo> out) {
        if (layers == null) {
            return;
        }
        for (LayerInfo layer : layers) {
            if (layer == null) {
                continue;
            }
            if (layer.getName() != null && !layer.getName().isBlank()) {
                out.add(layer);
            }
            flattenLayers(layer.getLayers(), out);
        }
    }

    /**
     * Get all WMS links from a collection.
     *
     * @param collectionId - The uuid
     * @return - List of WMS LinkModel objects from the collection
     */
    protected List<LinkModel> getWmsLinks(String collectionId) {
        ElasticSearchBase.SearchResult<StacCollectionModel> result = search.searchCollections(collectionId);

        if (result.getCollections().isEmpty()) {
            log.info("No collection found for collectionId: {}", collectionId);
            return Collections.emptyList();
        }

        StacCollectionModel model = result.getCollections().get(0);

        // Filter WMS links by ai:group marker, falling back to rel="wms"
        return model.getLinks()
                .stream()
                .filter(isWmsLink(WMS_LINK_MARKER))
                .toList();
    }

    /**
     * Filter layers based on matching with WMS links or given layername
     * Primary matching logic:
     * Direct match by requested layer name (fuzzy match)
     * Fallback matching logic:
     * 1. Primary: link.title matches layer.name OR layer.title (fuzzy match)
     * 2. Fallback: extract layername from link URI, then layername matches layer.name OR layer.title (fuzzy match)
     *
     * @param collectionId - Collection uuid
     * @param layers       - List of layers to filter
     * @return Filtered list of WMS layers that have matching metadata WMS links
     */
    protected List<LayerInfo> filterLayers(String collectionId, FeatureRequest request, List<LayerInfo> layers) {
        // Direct match by requested layer name
        if (request != null && request.getLayerName() != null && !request.getLayerName().isEmpty()) {
            log.debug("=== Starting to match {} layers by layername {} ===", layers.size(), request.getLayerName());
            String requestLayerName = request.getLayerName();

            // Prefer exact matches (full name incl. namespace prefix). Only if there
            // is no exact match do we fall back to the rough/namespace-insensitive match.
            List<LayerInfo> exactMatches = layers.stream()
                    .filter(layer ->
                            exactMatch(requestLayerName, layer.getName()) ||
                                    exactMatch(requestLayerName, layer.getTitle()))
                    .toList();
            if (!exactMatches.isEmpty()) {
                log.debug("Found {} exact match(es) for layername '{}', ignoring partial matches",
                        exactMatches.size(), requestLayerName);
                return exactMatches;
            }

            return layers.stream()
                    .filter(layer ->
                            roughlyMatch(requestLayerName, layer.getName()) ||
                                    roughlyMatch(requestLayerName, layer.getTitle()))
                    .toList();
        }

        // Fallback to matching by WMS links
        List<LinkModel> wmsLinks = getWmsLinks(collectionId);
        List<LayerInfo> filteredLayers = new ArrayList<>();

        log.debug("=== Starting to match {} layers by WMS links ===", layers.size());
        for (LayerInfo layer : layers) {
            boolean matched = false;

            for (LinkModel wmsLink : wmsLinks) {
                // Primary match: link.title matches layer.name OR layer.title.
                // Prefer an exact match (full name incl. namespace prefix) so that a
                // title like 'ea:GBR_GBRMPA_GBR-dry-reef' matches only the 'ea:'
                // layer and not 'ea-be:GBR_GBRMPA_GBR-dry-reef'.
                if (wmsLink.getTitle() != null) {
                    if (exactMatch(wmsLink.getTitle(), layer.getName()) ||
                            exactMatch(wmsLink.getTitle(), layer.getTitle())) {
                        log.debug("  ✓ Primary exact match found - WMS title '{}' matches layer '{}'",
                                wmsLink.getTitle(), layer.getName());
                        matched = true;
                        break;
                    }
                }

                // Sometimes the wms link.title is wrong but the link.url contains all information
                // Fallback match: extract layername from link URI (exact)
                if (wmsLink.getHref() != null) {
                    Optional<String> layername = extractLayernameOrTypenameFromUrl(wmsLink.getHref());
                    if (layername.isPresent()) {
                        if (exactMatch(layername.get(), layer.getName()) ||
                                exactMatch(layername.get(), layer.getTitle())) {
                            log.debug("  ✓ Fallback exact match found - layername '{}' matches layer '{}'",
                                    layername.get(), layer.getName());
                            matched = true;
                            break;
                        }
                    }
                }
            }

            if (matched) {
                filteredLayers.add(layer);
            }
        }

        // Only if no layer matched exactly do we fall back to the rough
        // (namespace-insensitive) matching, to avoid returning layers from a
        // different workspace when an exact match exists.
        if (filteredLayers.isEmpty()) {
            log.debug("=== No exact match; falling back to rough matching for {} layers ===", layers.size());
            for (LayerInfo layer : layers) {
                boolean matched = false;

                for (LinkModel wmsLink : wmsLinks) {
                    if (wmsLink.getTitle() != null) {
                        if (roughlyMatch(wmsLink.getTitle(), layer.getName()) ||
                                roughlyMatch(wmsLink.getTitle(), layer.getTitle())) {
                            log.debug("  ✓ Primary rough match found - WMS title '{}' matches layer '{}'",
                                    wmsLink.getTitle(), layer.getName());
                            matched = true;
                            break;
                        }
                    }

                    if (wmsLink.getHref() != null) {
                        Optional<String> layername = extractLayernameOrTypenameFromUrl(wmsLink.getHref());
                        if (layername.isPresent()) {
                            if (roughlyMatch(layername.get(), layer.getName()) ||
                                    roughlyMatch(layername.get(), layer.getTitle())) {
                                log.debug("  ✓ Fallback rough match found - layername '{}' matches layer '{}'",
                                        layername.get(), layer.getName());
                                matched = true;
                                break;
                            }
                        }
                    }
                }

                if (matched) {
                    filteredLayers.add(layer);
                }
            }
        }

        log.info("Filtered {} wms layers out of {} based on WMS link matching",
                filteredLayers.size(), layers.size());
        return filteredLayers;
    }

    /**
     * Fetch NCWMS Metadata from call GetMetadata in WMS server NCWMS service
     *
     * @param mapServerUrl - WMS server url
     * @param layername    - NCWMS layername
     * @return NCWMS metadata that could be attached to layers
     */
    protected Optional<NcWmsLayerInfo> fetchNCWMSMetadata(String mapServerUrl, String layername) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(mapServerUrl);
        builder.scheme("https"); // Force https

        wmsDefaultParam.getNcmetadata().forEach((key, value) -> {
            if (value != null) {
                builder.queryParam(key, value);
            }
        });
        builder.queryParam("layerName", layername);

        ResponseEntity<String> response = restTemplate.exchange(builder.toUriString(), HttpMethod.GET, pretendUserEntity, String.class);
        if (response.getStatusCode().is2xxSuccessful()) {
            try {
                return Optional.of(objectMapper.readValue(response.getBody(), NcWmsLayerInfo.class));
            } catch (JsonProcessingException e) {
                // Save to ignore
            }
        } else {
            return Optional.empty();
        }

        return Optional.empty();
    }
    /**
     * Get all layers from WMS GetCapabilities for a specific collection, it supports diff geoservers link for same uuid
     * Sometimes the URL provided by WMS link is not optimal, for example
     * <a href="https://www.cmar.csiro.au/geoserver/wms?&CQL_FILTER=SURVEY_NAME%20%3D%20%27FR199410%27">...</a>
     * will result in timeout due to too big query, if layername inside request have format xxx:yyyy or layname in the title then
     * we can use xxx as the workspace name and rewrite the URL to <a href="https://www.cmar.csiro.au/geoserver/xxx/wms">...</a>
     *
     * @param collectionId - The uuid
     * @param request      - The request param (can be null)
     * @return - List of LayerInfo objects filtered by WMS link matching
     */
    public List<LayerInfo> getCapabilitiesLayers(String collectionId, FeatureRequest request) {
        List<LinkModel> mapServerUrls = getMapServerUrl(collectionId, request);
        List<LayerInfo> results = new ArrayList<>();

        for (LinkModel model : mapServerUrls) {
            // Fetch all layers from GetCapabilities (this call is cached by URL)
            // Special rewrite to speed up query
            String url = rewriteUrlWithWorkSpace(
                    model.getHref(),
                    // We take user setting as higher priority, if it is null then use want to get all layer
                    // however this call need a layer name to rewrite, so if user do not set it we can find the value
                    // in the LinkModel title, this is because each wms link is for a specific layer, and layer name is
                    // the title of the link
                    request.getLayerName() != null ? request : FeatureRequest.builder().layerName(model.getTitle()).build()
            );

            List<LayerInfo> allLayers = self.fetchCapabilitiesLayersByUrl(url);
            List<LayerInfo> filteredLayers = filterLayers(collectionId, request, allLayers);

            // Special case for NCWMS layer where we need to call GetMetadata to find the related points for gridded data
            if (model.getHref().contains("/ncwms")) {
                if (filteredLayers.isEmpty()) {
                    // Most of the time the NCWMS layer does not match any WMS capability layers,
                    // we trust the NCWMS layernames from the metadata and try fetching NCWMS metadata for each
                    List<LinkModel> wmsLinks = getWmsLinks(collectionId);
                    for (LinkModel wmsLink : wmsLinks) {
                        Optional<String> layerName = extractLayernameOrTypenameFromLink(wmsLink);

                        if (layerName.isPresent()) {
                            Optional<NcWmsLayerInfo> ncWmsLayerInfo = fetchNCWMSMetadata(model.getHref(), layerName.get());

                            // Build LayerInfo with ncWmsLayerInfo
                            if (ncWmsLayerInfo.isPresent()) {
                                filteredLayers = List.of(
                                        LayerInfo.builder()
                                                .name(layerName.get())
                                                .title(layerName.get())
                                                .queryable("0")
                                                .ncWmsLayerInfo(ncWmsLayerInfo.get())
                                                .build()
                                );
                            }
                        }
                    }
                }

                filteredLayers.forEach(layer -> {
                    // For each ncwms layer, we attach the metadata
                    Optional<NcWmsLayerInfo> ncWmsLayerInfo = fetchNCWMSMetadata(model.getHref(), layer.getName());
                    ncWmsLayerInfo.ifPresent(layer::setNcWmsLayerInfo);
                });
            }


            if (filteredLayers.isEmpty()) {
                throw new GeoserverLayersNotFoundException("No WMS layer is found for uuid " + collectionId);
            }

            results.addAll(filteredLayers);
        }

        if(results.isEmpty()) {
            throw new GeoserverLayersNotFoundException("No valid WMS server url is found for uuid " + collectionId);
        }
        else {
            log.debug("Returning layers {}", results);
            return results;
        }
    }
}
