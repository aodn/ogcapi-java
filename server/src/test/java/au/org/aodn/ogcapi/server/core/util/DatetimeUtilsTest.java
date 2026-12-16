package au.org.aodn.ogcapi.server.core.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for DatetimeUtils
 */
public class DatetimeUtilsTest {

    @Test
    public void testDisplayUtcDownloadBoundary_DateOnlyUsesInclusiveDayLimits() {
        assertEquals("05 Jan 2024 00:00:00 UTC",
                DatetimeUtils.toDisplayUtcDownloadBoundary("2024-01-05", false));
        assertEquals("05 Jan 2024 23:59:59 UTC",
                DatetimeUtils.toDisplayUtcDownloadBoundary("2024-01-05", true));
    }

    @Test
    public void testDisplayUtcDownloadBoundary_MonthUsesInclusiveMonthLimits() {
        assertEquals("01 Feb 2024 00:00:00 UTC",
                DatetimeUtils.toDisplayUtcDownloadBoundary("02-2024", false));
        assertEquals("29 Feb 2024 23:59:59 UTC",
                DatetimeUtils.toDisplayUtcDownloadBoundary("02-2024", true));
    }

    @Test
    public void testDisplayUtcDownloadBoundary_NormalizesOffsetTimestamp() {
        assertEquals("05 Jan 2024 00:30:00 UTC",
                DatetimeUtils.toDisplayUtcDownloadBoundary("2024-01-05T11:30:00+11:00", false));
        assertEquals("05 Jan 2024 00:30:00 UTC",
                DatetimeUtils.toDisplayUtcDownloadBoundary("2024-01-05T00:30:00.123456789Z", true));
    }

    @Test
    public void testDisplayUtcDownloadBoundary_OmitsUnspecifiedValues() {
        assertEquals("", DatetimeUtils.toDisplayUtcDownloadBoundary("non-specified", false));
        assertEquals("", DatetimeUtils.toDisplayUtcDownloadBoundary(null, true));
    }

    @Test
    public void testCoverWholeUtcDays_SnapsIntervalToDayBounds() {
        assertEquals("1970-01-01T00:00:00Z/2026-10-08T23:59:59Z",
                DatetimeUtils.coverWholeUtcDays("1970-01-01T00:00:00Z/2026-10-08T23:46:31Z"));
    }

    @Test
    public void testCoverWholeUtcDays_LeavesInstantAndOpenEnds() {
        assertEquals("2022-07-13T05:30:00.000Z",
                DatetimeUtils.coverWholeUtcDays("2022-07-13T05:30:00.000Z"));
        assertEquals("../2026-10-08T23:59:59Z",
                DatetimeUtils.coverWholeUtcDays("../2026-10-08T23:46:31Z"));
        assertNull(DatetimeUtils.coverWholeUtcDays(null));
    }

    @Test
    public void testValidateAndFormatDate_ValidYYYY_MM_DD() {
        // Test valid YYYY-MM-DD format
        String result = DatetimeUtils.validateAndFormatDate("2023-01-15", true);
        assertEquals("2023-01-15", result);
    }

    @Test
    public void testValidateAndFormatDate_ValidMM_YYYY_StartDate() {
        // Test MM-YYYY format for start date (should return first day of month)
        String result = DatetimeUtils.validateAndFormatDate("01-2023", true);
        assertEquals("2023-01-01", result);
    }

    @Test
    public void testValidateAndFormatDate_ValidMM_YYYY_EndDate() {
        // Test MM-YYYY format for end date (should return last day of month)
        String result = DatetimeUtils.validateAndFormatDate("02-2023", false);
        assertEquals("2023-02-28", result);
    }

    @Test
    public void testValidateAndFormatDate_LeapYear() {
        // Test February in leap year
        String result = DatetimeUtils.validateAndFormatDate("02-2024", false);
        assertEquals("2024-02-29", result);
    }

    @Test
    public void testValidateAndFormatDate_Month31Days() {
        // Test month with 31 days
        String result = DatetimeUtils.validateAndFormatDate("01-2023", false);
        assertEquals("2023-01-31", result);
    }

    @Test
    public void testValidateAndFormatDate_Month30Days() {
        // Test month with 30 days
        String result = DatetimeUtils.validateAndFormatDate("04-2023", false);
        assertEquals("2023-04-30", result);
    }

    @Test
    public void testValidateAndFormatDate_NullDate() {
        // Test null date returns null
        String result = DatetimeUtils.validateAndFormatDate(null, true);
        assertNull(result, "Null date should return null");
    }

    @Test
    public void testValidateAndFormatDate_EmptyString() {
        // Test empty string returns null
        String result = DatetimeUtils.validateAndFormatDate("", true);
        assertNull(result, "Empty string should return null");
    }

    @Test
    public void testValidateAndFormatDate_WhitespaceString() {
        // Test whitespace string returns null
        String result = DatetimeUtils.validateAndFormatDate("   ", false);
        assertNull(result, "Whitespace string should return null");
    }

    @Test
    public void testValidateAndFormatDate_NonSpecified() {
        // Test "non-specified" returns null (case-insensitive)
        String result1 = DatetimeUtils.validateAndFormatDate(DatetimeUtils.NON_SPECIFIED_DATE, true);
        assertNull(result1, "non-specified should return null");

        String result2 = DatetimeUtils.validateAndFormatDate(DatetimeUtils.NON_SPECIFIED_DATE.toUpperCase(), false);
        assertNull(result2, "NON-SPECIFIED should return null");

        String result3 = DatetimeUtils.validateAndFormatDate("Non-Specified", true);
        assertNull(result3, "Non-Specified (mixed case) should return null");
    }

    @Test
    public void testValidateAndFormatDate_InvalidFormat() {
        // Test invalid format throws exception
        Exception exception = assertThrows(IllegalArgumentException.class, () -> DatetimeUtils.validateAndFormatDate("2023/01/15", true));
        assertTrue(exception.getMessage().contains("Date must be in MM-YYYY or YYYY-MM-DD format"));
    }

    @Test
    public void testValidateAndFormatDate_InvalidMonth() {
        // Test invalid month throws exception
        Exception exception = assertThrows(IllegalArgumentException.class, () -> DatetimeUtils.validateAndFormatDate("13-2023", true));
        assertTrue(exception.getMessage().contains("Invalid month in date"));
    }

    @Test
    public void testValidateAndFormatDate_InvalidFormat_Slashes() {
        // Test date with slashes instead of dashes
        Exception exception = assertThrows(IllegalArgumentException.class, () -> DatetimeUtils.validateAndFormatDate("2023/02/15", true));
        assertTrue(exception.getMessage().contains("Date must be in MM-YYYY or YYYY-MM-DD format"));
    }

    @Test
    public void testValidateAndFormatDate_IncompleteDate() {
        // Test incomplete date format
        Exception exception = assertThrows(IllegalArgumentException.class, () -> DatetimeUtils.validateAndFormatDate("2023-01", true));
        assertTrue(exception.getMessage().contains("Date must be in MM-YYYY or YYYY-MM-DD format"));
    }

    @Test
    public void testValidateAndFormatDate_RandomString() {
        // Test random string throws exception
        Exception exception = assertThrows(IllegalArgumentException.class, () -> DatetimeUtils.validateAndFormatDate("random-text", true));
        assertTrue(exception.getMessage().contains("Date must be in MM-YYYY or YYYY-MM-DD format"));
    }

    /**
     * The portal sends UTC date-times. Only the UTC day is kept.
     */
    @Test
    public void testValidateAndFormatDate_PortalDateTime() {
        assertEquals("2020-01-01", DatetimeUtils.validateAndFormatDate("2020-01-01T00:00:00Z", true));
        assertEquals("2020-01-31", DatetimeUtils.validateAndFormatDate("2020-01-31T23:59:59Z", false));
        assertEquals("2020-01-31", DatetimeUtils.validateAndFormatDate("2020-01-31T23:59:59.999Z", false));
    }

    @Test
    public void testValidateAndFormatDate_OffsetDateTimeUsesUtcDay() {
        // 2020-01-01T05:00:00+10:00 is 2019-12-31T19:00:00Z
        assertEquals("2019-12-31", DatetimeUtils.validateAndFormatDate("2020-01-01T05:00:00+10:00", true));
    }

    @Test
    public void testValidateAndFormatDate_DateTimeWithoutOffset() {
        // No offset, so the UTC day is not known
        Exception exception = assertThrows(IllegalArgumentException.class,
                () -> DatetimeUtils.validateAndFormatDate("2020-01-01T00:00:00", true));
        assertTrue(exception.getMessage().contains("Date must be in MM-YYYY or YYYY-MM-DD format"));
    }

    @Test
    public void testParseUtcDateTime_ValidUtcZulu() {
        java.time.OffsetDateTime result = DatetimeUtils.parseUtcDateTime("2026-06-16T00:00:00Z");
        assertEquals(java.time.ZoneOffset.UTC, result.getOffset());
        assertEquals(2026, result.getYear());
    }

    @Test
    public void testParseUtcDateTime_ValidZeroOffsetIsUtc() {
        // +00:00 is equivalent to UTC and should be accepted
        java.time.OffsetDateTime result = DatetimeUtils.parseUtcDateTime("2026-06-16T10:30:00+00:00");
        assertEquals(java.time.ZoneOffset.UTC, result.getOffset());
    }

    @Test
    public void testParseUtcDateTime_NonUtcOffsetRejected() {
        Exception exception = assertThrows(IllegalArgumentException.class, () ->
                DatetimeUtils.parseUtcDateTime("2026-06-16T10:30:00+10:00"));
        assertTrue(exception.getMessage().contains("UTC"));
    }

    @Test
    public void testParseUtcDateTime_MalformedRejected() {
        Exception exception = assertThrows(IllegalArgumentException.class, () ->
                DatetimeUtils.parseUtcDateTime("not-a-date"));
        assertTrue(exception.getMessage().contains("ISO-8601"));
    }

    @Test
    public void testParseUtcDateTime_DateOnlyRejected() {
        // A bare date has no time/offset and is not a valid OffsetDateTime
        assertThrows(IllegalArgumentException.class, () ->
                DatetimeUtils.parseUtcDateTime("2026-06-16"));
    }
}
