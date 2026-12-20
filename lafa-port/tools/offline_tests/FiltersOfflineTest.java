import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import local.jiege.hook.filters.FilterCatalog;
import local.jiege.hook.filters.FilterEntry;
import local.jiege.hook.filters.FilterScope;

/**
 * Offline tests for local.jiege.hook.filters (plain JVM, no device). Run by
 * tools/offline_tests/run.ps1; exits non-zero on the first failure.
 *
 * Covers the normal filter catalog (X10 清透/琥珀) and the group injection that puts its entries
 * into the camera's filter groups. Master mode is left stock and has no module catalog.
 */
public final class FiltersOfflineTest {
    private static int passed;

    public static void main(String[] args) throws Exception {
        catalogs();
        injector();
        System.out.println("PASS: " + passed + " checks");
    }

    // ---- Catalogs -------------------------------------------------------------------------

    private static void catalogs() {
        FilterCatalog normal = FilterCatalog.get();
        check("normal catalog: 清透, 琥珀", ids(normal.enabled()).equals(list("qing_tou.bin", "hu_po.bin")));
        check("X10 entries are HEAD", normal.find("hu_po.bin").placement == FilterEntry.Placement.HEAD);
        check("X10 entries keep the camera name", normal.find("qing_tou.bin").title == null
            && "camera_filter_oplus_qing_tou".equals(normal.find("qing_tou.bin").nameResource));
        check("X10 source is X10_PORT", normal.find("hu_po.bin").source == FilterEntry.Source.X10_PORT);
        check("master mode constant is professional", "professional".equals(FilterScope.MASTER_MODE));
        check("master mode is not a module scope", FilterScope.MASTER_MODE.equals("professional"));
        check("no master catalog entry", FilterCatalog.get().entries().size() == 2);
    }

    // ---- FilterGroupInjector --------------------------------------------------------------

    /** Stand-in for the camera's FilterGroup (addFrontAndBack / addBack, mBackTypeList). */
    public static final class FakeGroup {
        public final List<String> mBackTypeList = new ArrayList<>();
        public final List<String> mFrontTypeList = new ArrayList<>();
        public final List<Object> names = new ArrayList<>();

        FakeGroup(String... types) {
            for (String type : types) { mBackTypeList.add(type); mFrontTypeList.add(type); names.add("stock"); }
        }

        public void addFrontAndBack(String type, Object name) { addFrontAndBack(mBackTypeList.size(), type, name); }

        public void addFrontAndBack(int position, String type, Object name) {
            mBackTypeList.add(position, type);
            mFrontTypeList.add(Math.min(position, mFrontTypeList.size()), type);
            names.add(position, name);
        }

        public void addBack(String type, Object name) { addBack(mBackTypeList.size(), type, name); }

        public void addBack(int position, String type, Object name) {
            mBackTypeList.add(position, type);
            names.add(position, name);
        }
    }

    private static int inject(Object group, boolean backOnly, List<FilterEntry> entries) throws Exception {
        Class<?> injector = Class.forName("local.jiege.hook.filters.FilterGroupInjector");
        Method inject = injector.getDeclaredMethod("inject", Object.class, boolean.class, List.class, android.content.Context.class);
        inject.setAccessible(true);
        return (Integer) inject.invoke(null, group, backOnly, entries, null);
    }

    private static void injector() throws Exception {
        FakeGroup photo = new FakeGroup("default", "portra400_master.bin", "positive_master.bin");
        int added = inject(photo, false, FilterCatalog.get().enabled());
        check("photo group: X10 right after 标准", photo.mBackTypeList.subList(0, 3).equals(list("default", "qing_tou.bin", "hu_po.bin")));
        check("photo group: stock filters keep their order", photo.mBackTypeList.subList(3, 5).equals(list("portra400_master.bin", "positive_master.bin")));
        check("photo group: SDK names are R.string references",
            "R.string.camera_filter_oplus_qing_tou".equals(photo.names.get(photo.mBackTypeList.indexOf("qing_tou.bin"))));
        check("photo group: front list gets them too", photo.mFrontTypeList.size() == photo.mBackTypeList.size());
        List<String> before = new ArrayList<>(photo.mBackTypeList);
        check("photo group: second run adds nothing", inject(photo, false, FilterCatalog.get().enabled()) == 0 && photo.mBackTypeList.equals(before));

        FakeGroup night = new FakeGroup("default", "stock_night.bin");
        inject(night, true, FilterCatalog.get().enabled());
        check("night: back only", night.mBackTypeList.equals(list("default", "qing_tou.bin", "hu_po.bin", "stock_night.bin"))
            && night.mFrontTypeList.equals(list("default", "stock_night.bin")));

        // A group that already has one X10 filter (e.g. injected earlier) keeps HEAD order.
        FakeGroup partial = new FakeGroup("default", "qing_tou.bin", "stock.bin");
        inject(partial, false, FilterCatalog.get().enabled());
        check("partial: missing HEAD entry goes after the present one",
            partial.mBackTypeList.equals(list("default", "qing_tou.bin", "hu_po.bin", "stock.bin")));
    }

    // ---- helpers ----------------------------------------------------------------------------

    private static List<String> ids(List<FilterEntry> entries) {
        List<String> out = new ArrayList<>();
        for (FilterEntry entry : entries) out.add(entry.id);
        return out;
    }

    private static List<String> list(String... items) {
        return new ArrayList<>(Arrays.asList(items));
    }

    private static void check(String name, boolean ok) {
        if (!ok) {
            System.out.println("FAIL: " + name);
            System.exit(1);
        }
        passed++;
    }
}
