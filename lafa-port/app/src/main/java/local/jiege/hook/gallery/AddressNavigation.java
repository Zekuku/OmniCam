package local.jiege.hook.gallery;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.widget.TextView;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import local.jiege.hook.common.Log;

/**
 * Gallery photo details: tapping the address (tv_address) puts the photo's position on a map. The
 * coordinates come from the EXIF of the media object bound to the details card. Each map app
 * gets its own marker link with coordinates declared WGS-84 (as
 * EXIF stores them; the apps convert to their own datum), never a search. The gallery cannot see
 * which map apps are installed (package visibility), so all links go to the system chooser, which
 * drops the missing apps and opens a single remaining one directly. A photo without coordinates
 * opens nothing.
 */
public final class AddressNavigation {
    private static final String TAG = "AddressNavigation";

    /** Intent.EXTRA_AUTO_LAUNCH_SINGLE_CHOICE (hidden in the SDK). */
    private static final String AUTO_LAUNCH_SINGLE_CHOICE = "android.intent.extra.AUTO_LAUNCH_SINGLE_CHOICE";

    private static final String DETAILS_CARD =
        "com.oplus.gallery.photo_page.ui.section.details.widget.PhotoDetailsTimeCardView";
    private static final String DETAILS_DATA = "com.oplus.gallery.photo_page.viewmodel.details.g";

    private AddressNavigation() {}

    public static void installGallery(ClassLoader classLoader) {
        Log.guard(TAG, "address opens the map", () -> XposedHelpers.findAndHookMethod(
            DETAILS_CARD, classLoader, "e", DETAILS_DATA, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable()) return;
                    TextView address = (TextView) XposedHelpers.getObjectField(param.thisObject, "n");
                    if (address == null) return;
                    // This card can be rebound when the user swipes to another photo.
                    Object details = param.args[0];
                    Object item = details == null ? null : XposedHelpers.getObjectField(details, "e");
                    Uri uri = item == null ? null : (Uri) XposedHelpers.callMethod(item, "d");
                    address.setOnClickListener(uri == null ? null : view -> open((TextView) view, uri));
                    address.setClickable(uri != null);
                }
            }));
    }

    private static void open(TextView view, Uri uri) {
        String address = view.getText().toString();
        Context context = view.getContext();
        new Thread(() -> {
            double[] location = location(context, uri);
            if (location == null) {
                Log.i(TAG, "no coordinates for the selected photo");
                return;
            }
            List<Intent> maps = mapIntents(location[0], location[1], address);
            Intent intent = Intent.createChooser(maps.remove(0), "打开地图")
                .putExtra(Intent.EXTRA_INITIAL_INTENTS, maps.toArray(new Intent[0]))
                .putExtra(AUTO_LAUNCH_SINGLE_CHOICE, true);
            new Handler(Looper.getMainLooper()).post(() -> {
                try {
                    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (ActivityNotFoundException error) {
                    Log.e(TAG, "map app did not open", error);
                }
            });
        }, TAG).start();
    }

    /** Marker links for the map apps, coordinates in WGS-84. */
    private static List<Intent> mapIntents(double latitude, double longitude, String title) {
        String lat = String.format(Locale.ROOT, "%.7f", latitude);
        String lon = String.format(Locale.ROOT, "%.7f", longitude);
        String name = Uri.encode(title);
        String[][] apps = {
            {"com.autonavi.minimap", "androidamap://viewMap?sourceApplication=OmniCam&poiname=" + name + "&lat=" + lat + "&lon=" + lon + "&dev=1"},
            {"com.baidu.BaiduMap", "baidumap://map/marker?location=" + lat + "," + lon + "&title=" + name + "&content=" + name + "&coord_type=wgs84&src=local.jiege.camera"},
            {"com.tencent.map", "qqmap://map/marker?marker=coord:" + lat + "," + lon + ";title:" + name + "&coord_type=1&referer=OmniCam"},
        };
        List<Intent> intents = new ArrayList<>();
        for (String[] app : apps) {
            intents.add(new Intent(Intent.ACTION_VIEW, Uri.parse(app[1])).setPackage(app[0]));
        }
        return intents;
    }

    /** Read the selected item's EXIF with location data unredacted. */
    private static double[] location(Context context, Uri uri) {
        Uri original = "media".equals(uri.getAuthority()) ? MediaStore.setRequireOriginal(uri) : uri;
        try (InputStream in = context.getContentResolver().openInputStream(original)) {
            if (in == null) return null;
            ExifInterface exif = new ExifInterface(in);
            float[] latLong = new float[2];
            return exif.getLatLong(latLong) ? new double[] {latLong[0], latLong[1]} : null;
        } catch (Exception error) {
            Log.e(TAG, "selected photo EXIF unreadable", error);
            return null;
        }
    }
}
