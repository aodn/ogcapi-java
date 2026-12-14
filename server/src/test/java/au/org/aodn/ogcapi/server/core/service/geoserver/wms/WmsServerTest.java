package au.org.aodn.ogcapi.server.core.service.geoserver.wms;

import au.org.aodn.ogcapi.server.core.configuration.Config;
import au.org.aodn.ogcapi.server.core.configuration.GeoServerConfigTest;
import au.org.aodn.ogcapi.server.core.configuration.TestConfig;
import au.org.aodn.ogcapi.server.core.configuration.GeoServerConfig;
import au.org.aodn.ogcapi.server.core.exception.GeoserverFieldsNotFoundException;
import au.org.aodn.stac.model.StacCollectionModel;
import au.org.aodn.stac.model.LinkModel;
import au.org.aodn.ogcapi.server.core.model.ogc.FeatureRequest;
import au.org.aodn.ogcapi.server.core.model.ogc.wms.DescribeLayerResponse;
import au.org.aodn.ogcapi.server.core.model.ogc.wms.FeatureInfoResponse;
import au.org.aodn.ogcapi.server.core.service.ElasticSearchBase;
import au.org.aodn.ogcapi.server.core.service.Search;
import au.org.aodn.ogcapi.server.core.service.geoserver.wfs.WfsDefaultParam;
import com.fasterxml.jackson.core.JsonProcessingException;
import org.junit.jupiter.api.*;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.cache.CacheAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponents;
import org.springframework.web.util.UriComponentsBuilder;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static au.org.aodn.ogcapi.server.core.service.geoserver.wfs.WfsDefaultParam.WFS_LINK_MARKER;
import static au.org.aodn.ogcapi.server.core.service.geoserver.wms.WmsDefaultParam.WMS_LINK_MARKER;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@SpringBootTest(
        classes = {
                TestConfig.class,
                Config.class,
                GeoServerConfigTest.class,
                GeoServerConfig.class,
                WmsDefaultParam.class,
                WfsDefaultParam.class,
                JacksonAutoConfiguration.class,
                CacheAutoConfiguration.class}
)
public class WmsServerTest {
    // Inject the mock bean on the fly to avoid dependency issue
    // we do not need this bean's function in this test
    @MockitoBean
    protected Search search;

    @Autowired
    protected RestTemplate restTemplate;

    @Autowired
    protected WmsServer wmsServer;

    @Autowired
    @Qualifier("pretendUserEntity")
    private HttpEntity<?> entity;

    @BeforeEach
    public void before() {
        Mockito.reset(restTemplate);
    }

    @Test
    public void verifyWfsDescribeLayerUrlGenCorrect() {
        FeatureRequest featureRequest = FeatureRequest
                .builder()
                .layerName("imos:argo_profile_map")
                .build();

        List<String> urls = wmsServer.createMapDescribeUrl("http://geoserver-123.aodn.org.au/geoserver/wms", "id", featureRequest);

        assertEquals(1, urls.size());

        // Only the geoserver url is expected, tilecache.aodn.org.au is decommissioned
        String expectedUrl = "http://geoserver-123.aodn.org.au/geoserver/wms?LAYERS=imos:argo_profile_map&SERVICE=WMS&VERSION=1.1.1&REQUEST=DescribeLayer";
        UriComponents expected = UriComponentsBuilder.fromUriString(expectedUrl).build();

        UriComponents result = UriComponentsBuilder.fromUriString(urls.get(0)).build();
        assertEquals(expected.getScheme(), result.getScheme());
        assertEquals(expected.getPath(), result.getPath());
        assertEquals(expected.getHost(), result.getHost());

        expected.getQueryParams()
                .forEach((key, value) ->
                        assertEquals(expected.getQueryParams().get(key), result.getQueryParams().get(key), key)
                );
    }

    @Test
    public void verifyWfsDescribeLayerUrlGenCorrectForNCWMS() {
        FeatureRequest featureRequest = FeatureRequest
                .builder()
                .layerName("srs_ghrsst_l4_gamssa_url/analysed_sst")
                .build();

        List<String> urls = wmsServer.createMapDescribeUrl("http://geoserver-123.aodn.org.au/geoserver/ncwms", "id", featureRequest);

        assertEquals(2, urls.size());

        // First url will be cache one
        String expectedUrl = "http://geoserver-123.aodn.org.au/geoserver/ncwms?LAYERS=srs_ghrsst_l4_gamssa_url/analysed_sst&SERVICE=WMS&VERSION=1.1.1&REQUEST=DescribeLayer";
        UriComponents expected = UriComponentsBuilder.fromUriString(expectedUrl).build();
        UriComponents cached1 = UriComponentsBuilder.fromUriString(urls.get(0)).build();

        assertEquals(expected.getScheme(), cached1.getScheme());
        assertEquals(expected.getPath(), cached1.getPath());
        assertEquals(expected.getHost(), cached1.getHost());

        expected.getQueryParams()
                .forEach((key, value) ->
                        assertEquals(expected.getQueryParams().get(key), cached1.getQueryParams().get(key), key)
                );

        // The second url will be the original without cache
        expectedUrl = "http://geoserver-123.aodn.org.au/geoserver/ncwms?LAYERS=srs_ghrsst_l4_gamssa_url&SERVICE=WMS&VERSION=1.1.1&REQUEST=DescribeLayer";
        UriComponents expected2 = UriComponentsBuilder.fromUriString(expectedUrl).build();

        UriComponents nonCache = UriComponentsBuilder.fromUriString(urls.get(1)).build();
        assertEquals(expected2.getScheme(), nonCache.getScheme());
        assertEquals(expected2.getPath(), nonCache.getPath());
        assertEquals(expected2.getHost(), nonCache.getHost());

        expected2.getQueryParams()
                .forEach((key, value) ->
                        assertEquals(expected2.getQueryParams().get(key), nonCache.getQueryParams().get(key), key)
                );
    }

    @Test
    public void verifyWfsUrlGenCorrect() {
        FeatureRequest featureRequest = FeatureRequest
                .builder()
                .layerName("imos:argo_profile_map")
                .width(BigDecimal.valueOf(637L))
                .height(BigDecimal.valueOf(550L))
                .x(BigDecimal.valueOf(474L))
                .y(BigDecimal.valueOf(252L))
                .bbox(List.of(
                        BigDecimal.valueOf(-111.86719179153421),
                        BigDecimal.valueOf(-69.03714171275249),
                        BigDecimal.valueOf(111.8671917915342),
                        BigDecimal.valueOf(69.03714171275138)))
                .build();

        List<String> urls = wmsServer.createMapFeatureQueryUrl("http://geoserver-123.aodn.org.au/geoserver/wms", "id", featureRequest);

        assertEquals(1, urls.size());

        // Only the geoserver url is expected, tilecache.aodn.org.au is decommissioned
        String expectedUrl = "http://geoserver-123.aodn.org.au/geoserver/wms?LAYERS=imos:argo_profile_map&TRANSPARENT=TRUE&VERSION=1.1.1&FORMAT=text/html&EXCEPTIONS=application/vnd.ogc.se_xml&TILED=true&SERVICE=WMS&REQUEST=GetFeatureInfo&STYLES=&QUERYABLE=true&SRS=EPSG:3857&INFO_FORMAT=text/html&FEATURE_COUNT=100&BUFFER=10&WIDTH=637&HEIGHT=550&I=474&J=252&X=474&Y=252&QUERY_LAYERS=imos:argo_profile_map&BBOX=-111.86719179153421,-69.03714171275249,111.8671917915342,69.03714171275138";
        UriComponents expected = UriComponentsBuilder.fromUriString(expectedUrl).build();

        UriComponents result = UriComponentsBuilder.fromUriString(urls.get(0)).build();
        assertEquals(expected.getScheme(), result.getScheme());
        assertEquals(expected.getPath(), result.getPath());
        assertEquals(expected.getHost(), result.getHost());

        expected.getQueryParams()
                .forEach((key, value) ->
                        assertEquals(expected.getQueryParams().get(key), result.getQueryParams().get(key), key)
                );
    }

    @Test
    public void verifyNcwmsUrlGenCorrect() {
        FeatureRequest featureRequest = FeatureRequest
                .builder()
                .layerName("srs_ghrsst_l4_gamssa_url/analysed_sst")
                .width(BigDecimal.valueOf(637L))
                .height(BigDecimal.valueOf(550L))
                .x(BigDecimal.valueOf(254L))
                .y(BigDecimal.valueOf(191L))
                .bbox(List.of(
                        BigDecimal.valueOf(-111.86719179153421),
                        BigDecimal.valueOf(-69.03714171275249),
                        BigDecimal.valueOf(111.8671917915342),
                        BigDecimal.valueOf(69.03714171275138)))
                .build();

        List<String> urls = wmsServer.createMapFeatureQueryUrl("https://geoserver-123.aodn.org.au/geoserver/ncwms", "id", featureRequest);

        assertEquals(1, urls.size());

        String expectedUrl = "https://geoserver-123.aodn.org.au/geoserver/ncwms?LAYERS=srs_ghrsst_l4_gamssa_url/analysed_sst&TRANSPARENT=TRUE&VERSION=1.3.0&FORMAT=text/xml&EXCEPTIONS=application/vnd.ogc.se_xml&TILED=true&SERVICE=ncwms&REQUEST=GetFeatureInfo&STYLES=&QUERYABLE=true&CRS=EPSG:3857&INFO_FORMAT=text/xml&FEATURE_COUNT=100&BUFFER=10&WIDTH=637&HEIGHT=550&I=254&J=191&X=254&Y=191&QUERY_LAYERS=srs_ghrsst_l4_gamssa_url/analysed_sst&BBOX=-111.86719179153421,-69.03714171275249,111.8671917915342,69.03714171275138";
        UriComponents expected = UriComponentsBuilder.fromUriString(expectedUrl).build();
        UriComponents result = UriComponentsBuilder.fromUriString(urls.get(0)).build();

        assertEquals(expected.getScheme(), result.getScheme());
        assertEquals(expected.getPath(), result.getPath());
        assertEquals(expected.getHost(), result.getHost());

        expected.getQueryParams()
                .forEach((key, value) ->
                        assertEquals(expected.getQueryParams().get(key), result.getQueryParams().get(key))
                );
    }

    @Test
    public void verifyHandleServiceExceptionReportCorrect() {
        FeatureRequest request = FeatureRequest.builder().layerName("srs_ghrsst_l4_gamssa_url/").build();

        ElasticSearchBase.SearchResult<StacCollectionModel> stac = new ElasticSearchBase.SearchResult<>();
        stac.setCollections(new ArrayList<>());
        stac.getCollections().add(
                StacCollectionModel
                        .builder()
                        .links(List.of(
                                LinkModel.builder()
                                        .href("http://geoserver-123.aodn.org.au/geoserver/wms")
                                        .title(request.getLayerName())
                                        .aiGroup(WMS_LINK_MARKER)
                                        .build())
                        )
                        .build()
        );

        String r = """
                <?xml version="1.0" encoding="UTF-8" standalone="no"?>
                <!DOCTYPE ServiceExceptionReport SYSTEM "https://geoserver-123.aodn.org.au/geoserver/schemas/wms/1.1.1/WMS_exception_1_1_1.dtd">
                <ServiceExceptionReport version="1.1.1" >
                    <ServiceException code="LayerNotDefined" locator="MapLayerInfoKvpParser">
                      srs_ghrsst_l4_gamssa_url/: no such layer on this server
                </ServiceException>
                </ServiceExceptionReport>""";

        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), eq(entity), eq(String.class)))
                .thenReturn(ResponseEntity.ok(r));

        String id = "id";

        when(search.searchCollections(eq(id)))
                .thenReturn(stac);

        // When layer is not found on the server, DownloadableFieldsNotFoundException is thrown
        assertThrows(GeoserverFieldsNotFoundException.class, () -> wmsServer.describeLayer(id, request),
                "DownloadableFieldsNotFoundException expected when layer is not found on server");
    }

    @Test
    public void describeLayer_withRelWmsFallback_returnsResult() {
        // Link has rel="wms" but no aiGroup — getMapServerUrl should find it via fallback
        FeatureRequest request = FeatureRequest.builder().layerName("imos:test_layer").build();

        ElasticSearchBase.SearchResult<StacCollectionModel> stac = new ElasticSearchBase.SearchResult<>();
        stac.setCollections(new ArrayList<>());
        stac.getCollections().add(
                StacCollectionModel
                        .builder()
                        .links(List.of(
                                LinkModel.builder()
                                        .rel("wms")
                                        .href("http://geoserver-123.aodn.org.au/geoserver/wms")
                                        .title(request.getLayerName())
                                        .build())  // no aiGroup
                        )
                        .build()
        );

        String describeLayerXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE WMS_DescribeLayerResponse SYSTEM "https://geoserver-123.aodn.org.au/geoserver/schemas/wms/1.1.1/WMS_DescribeLayerResponse.dtd">
                <WMS_DescribeLayerResponse version="1.1.1">
                    <LayerDescription name="imos:test_layer" wfs="https://geoserver-123.aodn.org.au/geoserver/wfs?" owsURL="https://geoserver-123.aodn.org.au/geoserver/wfs?" owsType="WFS">
                        <Query typeName="imos:test_layer"/>
                    </LayerDescription>
                </WMS_DescribeLayerResponse>""";

        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), eq(entity), eq(String.class)))
                .thenReturn(ResponseEntity.ok(describeLayerXml));

        String id = "id";
        when(search.searchCollections(eq(id))).thenReturn(stac);

        DescribeLayerResponse response = wmsServer.describeLayer(id, request);

        assertNotNull(response, "describeLayer should succeed when link is found via rel=wms fallback");
        assertNotNull(response.getLayerDescription());
        assertEquals("imos:test_layer", response.getLayerDescription().getName());
    }

    @Test
    public void verifyParseCorrect() throws JsonProcessingException {
        DescribeLayerResponse value = wmsServer.xmlMapper.readValue(
                """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <!DOCTYPE WMS_DescribeLayerResponse SYSTEM "https://geoserver-123.aodn.org.au/geoserver/schemas/wms/1.1.1/WMS_DescribeLayerResponse.dtd">
                        <WMS_DescribeLayerResponse version="1.1.1">
                            <LayerDescription name="imos:srs_ghrsst_l4_gamssa_url" wfs="https://geoserver-123.aodn.org.au/geoserver/wfs?" owsURL="https://geoserver-123.aodn.org.au/geoserver/wfs?" owsType="WFS">
                                <Query typeName="imos:srs_ghrsst_l4_gamssa_url"/>
                            </LayerDescription>
                        </WMS_DescribeLayerResponse>""", DescribeLayerResponse.class);

        assertEquals("imos:srs_ghrsst_l4_gamssa_url", value.getLayerDescription().getName());
        assertEquals("https://geoserver-123.aodn.org.au/geoserver/wfs?", value.getLayerDescription().getWfs());
        assertEquals("imos:srs_ghrsst_l4_gamssa_url", value.getLayerDescription().getQuery().getTypeName());
    }

    /**
     * ncWMS answer text/xml and nest the FeatureInfo inside a Feature element, make sure we still pick it up.
     */
    @Test
    public void verifyNcwmsFeatureInfoParseCorrect() throws JsonProcessingException {
        FeatureInfoResponse value = wmsServer.xmlMapper.readValue(
                """
                        <FeatureInfoResponse>
                            <longitude>95.33578364084919</longitude>
                            <latitude>-20.364301475359852</latitude>
                            <Feature>
                                <layer>sea_surface_temperature</layer>
                                <FeatureInfo>
                                    <id>sea_surface_temperature</id>
                                    <value>297.5120817180723</value>
                                </FeatureInfo>
                            </Feature>
                        </FeatureInfoResponse>""", FeatureInfoResponse.class);

        assertEquals(95.33578364084919, value.getLongitude());
        assertEquals(1, value.getFeature().size());
        assertEquals("sea_surface_temperature", value.getFeature().get(0).getLayer());

        // Before flatten the top level list is empty, that is why the popup was empty
        assertNull(value.getFeatureInfo());

        WmsServer.flattenFeatures(value);

        assertEquals(1, value.getFeatureInfo().size());
        assertEquals("sea_surface_temperature", value.getFeatureInfo().get(0).getId());
        assertEquals("297.5120817180723", value.getFeatureInfo().get(0).getValue());
    }

    @Test
    public void verifyXmlContentTypeAccepted() {
        assertTrue(WmsServer.isXml(MediaType.parseMediaType("text/xml;charset=ISO-8859-1")));
        assertTrue(WmsServer.isXml(MediaType.parseMediaType("application/xml")));
        assertTrue(WmsServer.isXml(MediaType.parseMediaType("application/vnd.ogc.gml+xml")));
        assertFalse(WmsServer.isXml(MediaType.TEXT_HTML));
        assertFalse(WmsServer.isXml(null));
    }

    /**
     * Test with only one dateTime field in the describe layer
     */
    @Test
    public void verifyCreateCQLSingleDateTime() {
        String uuid = "uuid1";
        String layer = "imos:srs_ghrsst_l4_gamssa_url";
        FeatureRequest request = FeatureRequest.builder()
                .datetime("2023-01-01/2023-12-31")
                .layerName(layer)
                .build();

        ElasticSearchBase.SearchResult<StacCollectionModel> stac = new ElasticSearchBase.SearchResult<>();
        stac.setCollections(new ArrayList<>());
        stac.getCollections().add(
                StacCollectionModel
                        .builder()
                        .links(List.of(
                                LinkModel.builder()
                                        .href("http://geoserver-123.aodn.org.au/geoserver/wfs")
                                        .title(request.getLayerName())
                                        .aiGroup(WFS_LINK_MARKER)
                                        .build())
                        )
                        .build()
        );
        // This sample contains 1 dateTime field
        String value =
                """
                        <?xml version="1.0" encoding="UTF-8"?><xsd:schema xmlns:gml="http://www.opengis.net/gml/3.2" xmlns:imos="imos.mod" xmlns:wfs="http://www.opengis.net/wfs/2.0" xmlns:xsd="http://www.w3.org/2001/XMLSchema" elementFormDefault="qualified" targetNamespace="imos.mod">
                          <xsd:import namespace="http://www.opengis.net/gml/3.2" schemaLocation="https://geoserver-123.aodn.org.au/geoserver/schemas/gml/3.2.1/gml.xsd"/>
                          <xsd:complexType name="srs_ghrsst_l4_gamssa_urlType">
                            <xsd:complexContent>
                              <xsd:extension base="gml:AbstractFeatureType">
                                <xsd:sequence>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="timestep_id" nillable="true" type="xsd:long"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="collection_name" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="file_url" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="size" nillable="true" type="xsd:double"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="time" nillable="true" type="xsd:dateTime"/>
                                </xsd:sequence>
                              </xsd:extension>
                            </xsd:complexContent>
                          </xsd:complexType>
                          <xsd:element name="srs_ghrsst_l4_gamssa_url" substitutionGroup="gml:AbstractFeature" type="imos:srs_ghrsst_l4_gamssa_urlType"/>
                        </xsd:schema>""";

        when(search.searchCollections(eq(uuid)))
                .thenReturn(stac);

        when(restTemplate.exchange(
                anyString(),
                eq(HttpMethod.GET),
                eq(entity),
                eq(String.class))
        ).thenReturn(ResponseEntity.ok(value));

        String result = wmsServer.createCQLFilter(uuid, request);

        assertEquals("CQL_FILTER=time DURING 2023-01-01/2023-12-31", result);
    }

    /**
     * Test with only one dateTime field in the describe layer with predefined cql
     */
    @Test
    public void verifyCreateCQLSingleDateTimeWithCQL() {
        String uuid = "uuid1";
        String layer = "imos:srs_ghrsst_l4_gamssa_url";
        FeatureRequest request = FeatureRequest.builder()
                .datetime("2023-01-01/2023-12-31")
                .layerName(layer)
                .build();

        ElasticSearchBase.SearchResult<StacCollectionModel> stac = new ElasticSearchBase.SearchResult<>();
        stac.setCollections(new ArrayList<>());
        stac.getCollections().add(
                StacCollectionModel
                        .builder()
                        .links(List.of(
                                LinkModel.builder()
                                        .href("http://geoserver-123.aodn.org.au/geoserver/wfs?cql_filter=set_code=1234")
                                        .title(request.getLayerName())
                                        .aiGroup(WFS_LINK_MARKER)
                                        .build())
                        )
                        .build()
        );
        // This sample contains 1 dateTime field
        String value =
                """
                        <?xml version="1.0" encoding="UTF-8"?><xsd:schema xmlns:gml="http://www.opengis.net/gml/3.2" xmlns:imos="imos.mod" xmlns:wfs="http://www.opengis.net/wfs/2.0" xmlns:xsd="http://www.w3.org/2001/XMLSchema" elementFormDefault="qualified" targetNamespace="imos.mod">
                          <xsd:import namespace="http://www.opengis.net/gml/3.2" schemaLocation="https://geoserver-123.aodn.org.au/geoserver/schemas/gml/3.2.1/gml.xsd"/>
                          <xsd:complexType name="srs_ghrsst_l4_gamssa_urlType">
                            <xsd:complexContent>
                              <xsd:extension base="gml:AbstractFeatureType">
                                <xsd:sequence>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="timestep_id" nillable="true" type="xsd:long"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="collection_name" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="file_url" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="size" nillable="true" type="xsd:double"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="time" nillable="true" type="xsd:dateTime"/>
                                </xsd:sequence>
                              </xsd:extension>
                            </xsd:complexContent>
                          </xsd:complexType>
                          <xsd:element name="srs_ghrsst_l4_gamssa_url" substitutionGroup="gml:AbstractFeature" type="imos:srs_ghrsst_l4_gamssa_urlType"/>
                        </xsd:schema>""";

        when(search.searchCollections(eq(uuid)))
                .thenReturn(stac);

        when(restTemplate.exchange(
                anyString(),
                eq(HttpMethod.GET),
                eq(entity),
                eq(String.class))
        ).thenReturn(ResponseEntity.ok(value));

        String result = wmsServer.createCQLFilter(uuid, request);

        assertEquals("CQL_FILTER=time DURING 2023-01-01/2023-12-31 AND set_code=1234", result);
    }

    /**
     * Test with only two or more dateTime field in the describe layer with predefined cql
     */
    @Test
    public void verifyCreateCQLMultiDateTimeWithCQL() {
        String uuid = "uuid1";
        String layer = "aatams_sattag_qc_ctd_profile_map";
        FeatureRequest request = FeatureRequest.builder()
                .datetime("2023-01-01/2023-12-31")
                .layerName(layer)
                .build();

        ElasticSearchBase.SearchResult<StacCollectionModel> stac = new ElasticSearchBase.SearchResult<>();
        stac.setCollections(new ArrayList<>());
        stac.getCollections().add(
                StacCollectionModel
                        .builder()
                        .links(List.of(
                                LinkModel.builder()
                                        .href("http://geoserver-123.aodn.org.au/geoserver/wfs?cql_filter=set_code=1234")
                                        .title(request.getLayerName())
                                        .aiGroup(WFS_LINK_MARKER)
                                        .build())
                        )
                        .build()
        );
        // This sample contains 1 dateTime field
        String value =
                """
                        <?xml version="1.0" encoding="UTF-8"?><xsd:schema xmlns:gml="http://www.opengis.net/gml/3.2" xmlns:imos="imos.mod" xmlns:wfs="http://www.opengis.net/wfs/2.0" xmlns:xsd="http://www.w3.org/2001/XMLSchema" elementFormDefault="qualified" targetNamespace="imos.mod">
                          <xsd:import namespace="http://www.opengis.net/gml/3.2" schemaLocation="https://geoserver-portal.aodn.org.au/geoserver/schemas/gml/3.2.1/gml.xsd"/>
                          <xsd:complexType name="aatams_sattag_qc_ctd_profile_mapType">
                            <xsd:complexContent>
                              <xsd:extension base="gml:AbstractFeatureType">
                                <xsd:sequence>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="file_id" nillable="true" type="xsd:long"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="profile_no" nillable="true" type="xsd:int"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="platform_number" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="project_name" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="pi_name" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="cycle_number" nillable="true" type="xsd:int"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="direction" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="data_centre" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="dc_reference" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="data_state_indicator" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="data_mode" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="inst_reference" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="wmo_inst_type" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="juld" nillable="true" type="xsd:dateTime"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="juld_qc" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="juld_location" nillable="true" type="xsd:dateTime"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="latitude" nillable="true" type="xsd:double"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="longitude" nillable="true" type="xsd:double"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="position_qc" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="positioning_system" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="profile_pres_qc" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="profile_temp_qc" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="profile_psal_qc" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="position" nillable="true" type="gml:GeometryPropertyType"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="smru_platform_code" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="wmo_platform_code" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="species_name" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="release_location" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="id" nillable="true" type="xsd:int"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="job_id" nillable="true" type="xsd:long"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="url" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="created" nillable="true" type="xsd:dateTime"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="modified" nillable="true" type="xsd:dateTime"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="first_indexed" nillable="true" type="xsd:dateTime"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="last_indexed" nillable="true" type="xsd:dateTime"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="last_indexed_run" nillable="true" type="xsd:int"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="size" nillable="true" type="xsd:double"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="deleted" nillable="true" type="xsd:boolean"/>
                                </xsd:sequence>
                              </xsd:extension>
                            </xsd:complexContent>
                          </xsd:complexType>
                          <xsd:element name="aatams_sattag_qc_ctd_profile_map" substitutionGroup="gml:AbstractFeature" type="imos:aatams_sattag_qc_ctd_profile_mapType"/>
                        </xsd:schema>""";

        when(search.searchCollections(eq(uuid)))
                .thenReturn(stac);

        when(restTemplate.exchange(
                anyString(),
                eq(HttpMethod.GET),
                eq(entity),
                eq(String.class))
        ).thenReturn(ResponseEntity.ok(value));

        String result = wmsServer.createCQLFilter(uuid, request);

        assertEquals("CQL_FILTER=juld DURING 2023-01-01/2023-12-31 AND set_code=1234", result);
    }

    /**
     * Test where dateTime is a range start_xxx end_xxx
     */
    @Test
    public void verifyCreateCQLRangeDateTimeWithCQL() {
        String uuid = "uuid1";
        String layer = "aatams_sattag_qc_ctd_profile_map";
        FeatureRequest request = FeatureRequest.builder()
                .datetime("2023-01-01/2023-12-31")
                .layerName(layer)
                .build();

        ElasticSearchBase.SearchResult<StacCollectionModel> stac = new ElasticSearchBase.SearchResult<>();
        stac.setCollections(new ArrayList<>());
        stac.getCollections().add(
                StacCollectionModel
                        .builder()
                        .links(List.of(
                                LinkModel.builder()
                                        .href("http://geoserver-123.aodn.org.au/geoserver/wfs?cql_filter=set_code=1234")
                                        .title(request.getLayerName())
                                        .aiGroup(WFS_LINK_MARKER)
                                        .build())
                        )
                        .build()
        );
        // This sample contains 1 dateTime field
        String value =
                """
                        <?xml version="1.0" encoding="UTF-8"?><xsd:schema xmlns:gml="http://www.opengis.net/gml/3.2" xmlns:imos="imos.mod" xmlns:wfs="http://www.opengis.net/wfs/2.0" xmlns:xsd="http://www.w3.org/2001/XMLSchema" elementFormDefault="qualified" targetNamespace="imos.mod">
                          <xsd:import namespace="http://www.opengis.net/gml/3.2" schemaLocation="https://geoserver-portal.aodn.org.au/geoserver/schemas/gml/3.2.1/gml.xsd"/>
                          <xsd:complexType name="aatams_sattag_qc_ctd_profile_mapType">
                            <xsd:complexContent>
                              <xsd:extension base="gml:AbstractFeatureType">
                                <xsd:sequence>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="file_id" nillable="true" type="xsd:long"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="profile_no" nillable="true" type="xsd:int"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="platform_number" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="project_name" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="pi_name" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="cycle_number" nillable="true" type="xsd:int"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="direction" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="data_centre" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="dc_reference" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="data_state_indicator" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="data_mode" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="inst_reference" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="wmo_inst_type" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="start_juld" nillable="true" type="xsd:dateTime"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="juld_qc" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="end_juld" nillable="true" type="xsd:dateTime"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="latitude" nillable="true" type="xsd:double"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="longitude" nillable="true" type="xsd:double"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="position_qc" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="positioning_system" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="profile_pres_qc" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="profile_temp_qc" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="profile_psal_qc" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="position" nillable="true" type="gml:GeometryPropertyType"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="smru_platform_code" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="wmo_platform_code" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="species_name" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="release_location" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="id" nillable="true" type="xsd:int"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="job_id" nillable="true" type="xsd:long"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="url" nillable="true" type="xsd:string"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="created" nillable="true" type="xsd:dateTime"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="modified" nillable="true" type="xsd:dateTime"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="first_indexed" nillable="true" type="xsd:dateTime"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="last_indexed" nillable="true" type="xsd:dateTime"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="last_indexed_run" nillable="true" type="xsd:int"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="size" nillable="true" type="xsd:double"/>
                                  <xsd:element maxOccurs="1" minOccurs="0" name="deleted" nillable="true" type="xsd:boolean"/>
                                </xsd:sequence>
                              </xsd:extension>
                            </xsd:complexContent>
                          </xsd:complexType>
                          <xsd:element name="aatams_sattag_qc_ctd_profile_map" substitutionGroup="gml:AbstractFeature" type="imos:aatams_sattag_qc_ctd_profile_mapType"/>
                        </xsd:schema>""";

        when(search.searchCollections(eq(uuid)))
                .thenReturn(stac);

        when(restTemplate.exchange(
                anyString(),
                eq(HttpMethod.GET),
                eq(entity),
                eq(String.class))
        ).thenReturn(ResponseEntity.ok(value));

        String result = wmsServer.createCQLFilter(uuid, request);

        assertEquals("CQL_FILTER=start_juld >= 2023-01-01 AND end_juld <= 2023-12-31 AND set_code=1234", result);
    }

    @Test
    void testRewriteUrlWithWorkSpace() {
        FeatureRequest req = FeatureRequest.builder()
                .layerName("xxx:yyy")
                .build();

        // Case 1: Layer with workspace, URL without workspace
        String url1 = "https://example.com/geoserver/wms?service=WMS";
        String result1 = WmsServer.rewriteUrlWithWorkSpace(url1, req);
        assertEquals("https://example.com/geoserver/xxx/wms?service=WMS", result1);

        // Case 2: No workspace in layer name
        req.setLayerName("yyy");
        String result2 = WmsServer.rewriteUrlWithWorkSpace(url1, req);
        assertEquals(url1, result2);

        // Case 3: Workspace already in URL
        req.setLayerName("xxx:yyy");
        String url3 = "https://example.com/geoserver/xxx/wms";
        String result3 = WmsServer.rewriteUrlWithWorkSpace(url3, req);
        assertEquals(url3, result3);

        // Case 4: Different service (wfs)
        req.setLayerName("xxx:yyy");
        String url4 = "https://example.com/geoserver/wfs";
        String result4 = WmsServer.rewriteUrlWithWorkSpace(url4, req);
        assertEquals("https://example.com/geoserver/xxx/wfs", result4);
    }

    private FeatureRequest mapTileRequest(String layer) {
        return FeatureRequest.builder()
                .layerName(layer)
                .bbox(List.of(BigDecimal.valueOf(-10), BigDecimal.valueOf(-20), BigDecimal.valueOf(10), BigDecimal.valueOf(20)))
                .build();
    }

    private void stubWmsLink(String uuid, FeatureRequest request, String href) {
        ElasticSearchBase.SearchResult<StacCollectionModel> stac = new ElasticSearchBase.SearchResult<>();
        stac.setCollections(new ArrayList<>());
        stac.getCollections().add(
                StacCollectionModel.builder()
                        .links(List.of(
                                LinkModel.builder()
                                        .href(href)
                                        .title(request.getLayerName())
                                        .aiGroup(WMS_LINK_MARKER)
                                        .build()))
                        .build()
        );
        when(search.searchCollections(eq(uuid))).thenReturn(stac);
    }

    /**
     * A CQL_FILTER inside the WMS link of the metadata must be url decoded and passed to the GetMap url,
     * so "/" and quotes reach geoserver as is instead of %2F, %27.
     */
    @Test
    public void verifyCreateMapQueryUrlDecodesCqlFilterInLink() {
        String uuid = "uuid1";
        FeatureRequest request = mapTileRequest("imos:argo_profile_map");
        String href = "http://geoserver-123.aodn.org.au/geoserver/wms?CQL_FILTER=platform%3D%27a%2Fb%27";
        stubWmsLink(uuid, request, href);

        List<String> urls = wmsServer.createMapQueryUrl(href, uuid, request);

        assertNotNull(urls);
        assertEquals(1, urls.size());
        String url = urls.get(0);
        assertTrue(url.startsWith("https://geoserver-123.aodn.org.au/geoserver/wms?"), url);
        assertTrue(url.contains("CQL_FILTER=platform='a/b'"), url);
        assertFalse(url.contains("%2F"), url);
        assertFalse(url.contains("%27"), url);
        assertTrue(url.contains("LAYERS=imos:argo_profile_map"), url);
    }

    /**
     * The CQL_FILTER key in the link is matched ignoring case.
     */
    @Test
    public void verifyCreateMapQueryUrlCqlFilterKeyCaseInsensitive() {
        String uuid = "uuid1";
        FeatureRequest request = mapTileRequest("imos:argo_profile_map");
        String href = "http://geoserver-123.aodn.org.au/geoserver/wms?cql_filter=set_code%3D1234";
        stubWmsLink(uuid, request, href);

        List<String> urls = wmsServer.createMapQueryUrl(href, uuid, request);

        assertNotNull(urls);
        assertTrue(urls.get(0).contains("CQL_FILTER=set_code=1234"), urls.get(0));
    }

    /**
     * Without CQL in the link, no CQL_FILTER is added by the link handling.
     */
    @Test
    public void verifyCreateMapQueryUrlWithoutCqlInLink() {
        String uuid = "uuid1";
        FeatureRequest request = mapTileRequest("imos:argo_profile_map");
        String href = "http://geoserver-123.aodn.org.au/geoserver/wms";
        stubWmsLink(uuid, request, href);

        List<String> urls = wmsServer.createMapQueryUrl(href, uuid, request);

        assertNotNull(urls);
        assertEquals(1, urls.size());
        assertFalse(urls.get(0).contains("CQL_FILTER"), urls.get(0));
        assertTrue(urls.get(0).contains("BBOX=-10,-20,10,20"), urls.get(0));
    }

    /**
     * ncWMS does not support CQL, so the link CQL is still collected but the url must not carry the
     * wms only cql appended at the end. Verify url is built and keeps TIME.
     */
    @Test
    public void verifyCreateMapQueryUrlNcwmsKeepsTime() {
        String uuid = "uuid1";
        FeatureRequest request = FeatureRequest.builder()
                .layerName("srs_ghrsst_l4_gamssa_url/analysed_sst")
                .datetime("2023-01-01/2023-12-31")
                .bbox(List.of(BigDecimal.valueOf(-10), BigDecimal.valueOf(-20), BigDecimal.valueOf(10), BigDecimal.valueOf(20)))
                .build();
        String href = "http://geoserver-123.aodn.org.au/geoserver/ncwms";

        List<String> urls = wmsServer.createMapQueryUrl(href, uuid, request);

        assertNotNull(urls);
        assertEquals(1, urls.size());
        assertTrue(urls.get(0).contains("SERVICE=ncwms"), urls.get(0));
        assertTrue(urls.get(0).contains("TIME=2023-01-01/2023-12-31"), urls.get(0));
    }

    @Test
    public void verifyLegendUrlGenCorrect() {
        FeatureRequest request = FeatureRequest.builder()
                .layerName("imos:argo_profile_map")
                .build();

        String url = wmsServer.createLegendUrl("http://geoserver-123.aodn.org.au/geoserver/wms", request);
        assertNotNull(url);

        // Legend is forced to https, uses REQUEST=GetLegendGraphic and the default image/png
        String expectedUrl = "https://geoserver-123.aodn.org.au/geoserver/wms?SERVICE=WMS&VERSION=1.1.1&REQUEST=GetLegendGraphic&FORMAT=image/png&LEGEND_OPTIONS=forceLabels:on&LAYER=imos:argo_profile_map";
        UriComponents expected = UriComponentsBuilder.fromUriString(expectedUrl).build();
        UriComponents result = UriComponentsBuilder.fromUriString(url).build();

        assertEquals(expected.getScheme(), result.getScheme());
        assertEquals(expected.getHost(), result.getHost());
        assertEquals(expected.getPath(), result.getPath());

        expected.getQueryParams()
                .forEach((key, value) ->
                        assertEquals(value, result.getQueryParams().get(key), key)
                );

        // GetLegendGraphic uses LAYER (singular), never GetMap's LAYERS
        assertNull(result.getQueryParams().get("LAYERS"));
    }

    @Test
    public void createLegendUrl_rejectsUnsafeLayerName() {
        String base = "https://geoserver-123.aodn.org.au/geoserver/wms";
        // A normal layer name builds a url
        assertNotNull(wmsServer.createLegendUrl(base,
                FeatureRequest.builder().layerName("imos:argo_profile_map").build()));
        // A crafted layer name is rejected (SSRF guard) -> null
        assertNull(wmsServer.createLegendUrl(base,
                FeatureRequest.builder().layerName("x?SERVICE=WMS&url=http://evil").build()));
    }

    @Test
    public void getLegend_returnsImageBytesFromServer() {
        String id = "id";
        FeatureRequest request = FeatureRequest.builder().layerName("imos:argo_profile_map").build();

        ElasticSearchBase.SearchResult<StacCollectionModel> stac = new ElasticSearchBase.SearchResult<>();
        stac.setCollections(new ArrayList<>());
        stac.getCollections().add(
                StacCollectionModel.builder()
                        .links(List.of(
                                LinkModel.builder()
                                        .href("http://geoserver-123.aodn.org.au/geoserver/wms")
                                        .title(request.getLayerName())
                                        .aiGroup(WMS_LINK_MARKER)
                                        .build()))
                        .build()
        );
        when(search.searchCollections(eq(id))).thenReturn(stac);

        byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G'};
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.IMAGE_PNG);
        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), eq(entity), eq(byte[].class)))
                .thenReturn(new ResponseEntity<>(png, headers, HttpStatus.OK));

        byte[] result = assertDoesNotThrow(() -> wmsServer.getLegend(id, request));
        assertArrayEquals(png, result);
    }

    // Head of the geoserver default html answer, same for hit and no hit
    private static final String FEATURE_INFO_HEAD = """
            <html>
              <head>
                <title>GeoServer GetFeatureInfo output</title>
              </head>
              <style type="text/css">
                table.featureInfo th { font-weight:bold; }
              </style>
            """;

    // Custom template from AIMS (GBR Genomics), it does not use the featureInfo class
    private static final String CUSTOM_HIT_HTML = FEATURE_INFO_HEAD + """
              <body>
                <style>
                  table.SeawaterIlluminaReads { border: 1px solid #000000; }
                </style>
                <h3>Seawater Illumina Reads</h3>
                <table class="SeawaterIlluminaReads">
                  <tr><th>Reef Name</th><th>Sample Date</th></tr>
                  <tr><td>MCSWEENEY REEF</td><td>23/11/2019</td></tr>
                </table>
              </body>
            </html>""";

    // A custom template that prints a title even with no feature
    private static final String CUSTOM_TITLE_ONLY_HTML = FEATURE_INFO_HEAD + """
              <body>
                <h3>Seawater Illumina Reads</h3>
                <table class="SeawaterIlluminaReads">
                  <tr><th>Reef Name</th><th>Sample Date</th></tr>
                </table>
              </body>
            </html>""";

    // What AIMS answers for a click with no feature
    private static final String EMPTY_BODY_HTML = FEATURE_INFO_HEAD + """
              <body>

              </body>
            </html>""";

    private static final String DEFAULT_HIT_HTML = FEATURE_INFO_HEAD + """
              <body>
                <table class="featureInfo">
                  <caption class="featureInfo">argo_profile_map</caption>
                  <tr><th>platform_number</th></tr>
                  <tr><td>5905023</td></tr>
                </table>
              </body>
            </html>""";

    private static final String JSON_ONE_FEATURE = """
            {"type":"FeatureCollection","features":[{"type":"Feature","id":"reads.1","geometry":null,"properties":{"reef_name":"MCSWEENEY REEF"}}],"totalFeatures":"unknown","numberReturned":1}""";

    private static final String JSON_NO_FEATURE = """
            {"type":"FeatureCollection","features":[],"totalFeatures":"unknown","numberReturned":0}""";

    private FeatureRequest stubFeatureInfoRequest(String uuid) {
        FeatureRequest request = FeatureRequest.builder()
                .layerName("aims:GBR-Genomics-Database_Seawater-Illumina-Reads")
                .x(BigDecimal.valueOf(128))
                .y(BigDecimal.valueOf(128))
                .width(BigDecimal.valueOf(256))
                .height(BigDecimal.valueOf(256))
                .bbox(List.of(BigDecimal.valueOf(-10), BigDecimal.valueOf(-20), BigDecimal.valueOf(10), BigDecimal.valueOf(20)))
                .build();
        stubWmsLink(uuid, request, "http://geoserver-123.aodn.org.au/geoserver/wms");
        return request;
    }

    private void stubHtmlAnswer(String html) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.TEXT_HTML);
        when(restTemplate.exchange(contains("INFO_FORMAT=text/html"), eq(HttpMethod.GET), eq(entity), eq(String.class)))
                .thenReturn(new ResponseEntity<>(html, headers, HttpStatus.OK));
    }

    private void stubJsonAnswer(String json) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        // Use doReturn so we can stub again after a thenThrow
        Mockito.doReturn(new ResponseEntity<>(json, headers, HttpStatus.OK))
                .when(restTemplate).exchange(contains("INFO_FORMAT=application/json"), eq(HttpMethod.GET), eq(entity), eq(String.class));
    }

    private void verifyJsonCalled(int times) {
        Mockito.verify(restTemplate, Mockito.times(times))
                .exchange(contains("INFO_FORMAT=application/json"), eq(HttpMethod.GET), eq(entity), eq(String.class));
    }

    @Test
    public void verifyHasBodyContent() {
        assertTrue(WmsServer.hasBodyContent(CUSTOM_HIT_HTML));
        assertTrue(WmsServer.hasBodyContent(DEFAULT_HIT_HTML));
        assertTrue(WmsServer.hasBodyContent("<BODY class=\"x\"><p>data</p></BODY>"));
        // No body tag, check the whole text
        assertTrue(WmsServer.hasBodyContent("<p>data</p>"));

        assertFalse(WmsServer.hasBodyContent(EMPTY_BODY_HTML));
        assertFalse(WmsServer.hasBodyContent("<html><body> <!-- nothing here --> </body></html>"));
        assertFalse(WmsServer.hasBodyContent(""));
        assertFalse(WmsServer.hasBodyContent(null));
    }

    /**
     * Custom template html is returned when json says there is a feature.
     */
    @Test
    public void getMapFeatures_customHtmlWithJsonFeature_returnsHtml() throws Exception {
        String uuid = "uuid1";
        FeatureRequest request = stubFeatureInfoRequest(uuid);
        stubHtmlAnswer(CUSTOM_HIT_HTML);
        stubJsonAnswer(JSON_ONE_FEATURE);

        FeatureInfoResponse response = wmsServer.getMapFeatures(uuid, request);

        assertNotNull(response);
        assertTrue(response.getHtml().contains("MCSWEENEY REEF"));
        // The json check asks for one feature only, at the same point
        Mockito.verify(restTemplate).exchange(
                argThat((String url) -> url.contains("INFO_FORMAT=application/json")
                        && url.contains("FEATURE_COUNT=1")
                        && url.contains("X=128")
                        && url.contains("BBOX=-10,-20,10,20")),
                eq(HttpMethod.GET), eq(entity), eq(String.class));
    }

    /**
     * Custom template prints a title with no feature, json says no feature, so no popup.
     */
    @Test
    public void getMapFeatures_customHtmlWithoutJsonFeature_returnsNull() throws Exception {
        String uuid = "uuid1";
        FeatureRequest request = stubFeatureInfoRequest(uuid);
        stubHtmlAnswer(CUSTOM_TITLE_ONLY_HTML);
        stubJsonAnswer(JSON_NO_FEATURE);

        assertNull(wmsServer.getMapFeatures(uuid, request));
        verifyJsonCalled(1);
    }

    /**
     * If we cannot confirm with json, we do not show the custom html.
     */
    @Test
    public void getMapFeatures_customHtmlJsonCheckFails_returnsNull() throws Exception {
        String uuid = "uuid1";
        FeatureRequest request = stubFeatureInfoRequest(uuid);
        stubHtmlAnswer(CUSTOM_HIT_HTML);

        // Server error
        when(restTemplate.exchange(contains("INFO_FORMAT=application/json"), eq(HttpMethod.GET), eq(entity), eq(String.class)))
                .thenThrow(new RestClientException("server error"));
        assertNull(wmsServer.getMapFeatures(uuid, request));

        // Server does not support json and answers an xml exception
        stubJsonAnswer("<ServiceExceptionReport><ServiceException>no json</ServiceException></ServiceExceptionReport>");
        assertNull(wmsServer.getMapFeatures(uuid, request));
    }

    /**
     * Empty body means no feature, no need to ask json.
     */
    @Test
    public void getMapFeatures_emptyBody_returnsNullWithoutJsonCheck() throws Exception {
        String uuid = "uuid1";
        FeatureRequest request = stubFeatureInfoRequest(uuid);
        stubHtmlAnswer(EMPTY_BODY_HTML);

        assertNull(wmsServer.getMapFeatures(uuid, request));
        verifyJsonCalled(0);
    }

    /**
     * Default geoserver template works as before, no need to ask json.
     */
    @Test
    public void getMapFeatures_defaultTemplate_returnsHtmlWithoutJsonCheck() throws Exception {
        String uuid = "uuid1";
        FeatureRequest request = stubFeatureInfoRequest(uuid);
        stubHtmlAnswer(DEFAULT_HIT_HTML);

        FeatureInfoResponse response = wmsServer.getMapFeatures(uuid, request);

        assertNotNull(response);
        assertTrue(response.getHtml().contains("5905023"));
        verifyJsonCalled(0);
    }
}
