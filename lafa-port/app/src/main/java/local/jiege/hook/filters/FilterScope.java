package local.jiege.hook.filters;

/**
 * Filter scopes. Only the normal (non-master) scope has a module catalog: master mode keeps the
 * camera's own filter list. {@link #MASTER_MODE} is the mode name the master LUT-slot hooks
 * compare against.
 */
public final class FilterScope {
    /** Mode name of master mode (the camera calls it "professional"). */
    public static final String MASTER_MODE = "professional";

    private FilterScope() {}
}
