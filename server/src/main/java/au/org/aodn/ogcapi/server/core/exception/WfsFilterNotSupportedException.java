package au.org.aodn.ogcapi.server.core.exception;

/**
 * The WFS layer has no field for a filter the user set, so the download would ignore it.
 * The portal shows the message to the user and adds the support contact itself.
 */
public class WfsFilterNotSupportedException extends RuntimeException {

    public WfsFilterNotSupportedException(boolean timeMissing, boolean spatialMissing) {
        super(buildMessage(timeMissing, spatialMissing));
    }

    private static String buildMessage(boolean timeMissing, boolean spatialMissing) {
        String filters;
        if (timeMissing && spatialMissing) {
            filters = "time and spatial filters";
        } else if (timeMissing) {
            filters = "time filter";
        } else {
            filters = "spatial filter";
        }
        return "The " + filters + " can't be applied to this download because of a data issue.";
    }
}
