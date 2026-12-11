package local.jiege.hook.natural;

import java.util.Iterator;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Normal-photo "natural" edit of the stock conf_tuning_params.json: turns the AI detail enhancement
 * off and zeroes the local contrast enhancement (LCE) strengths, where this build has them. The
 * result is served to the camera algorithms in place of the ODM file (native side: natural_mode.cpp).
 */
final class NaturalConfig {
    /** Sections holding the EnhanceNet (AI detail) blend weights. */
    private static final String[] ENHANCE_SECTIONS = {"EnhanceNetParamsSet", "EnhanceNetJDDGANParamsSet"};
    /** The section's own on/off switch. */
    private static final String ENHANCE_ENABLE = "configEnhanceNetParamsEnable";
    private static final Pattern ENHANCE_WEIGHT = Pattern.compile(".*(BlendWeight|MaskWeight)$");
    /** Section with the hair USM and the LCE strengths. */
    private static final String TMC_SECTION = "TMCParamsSet";
    private static final Pattern USM_STRENGTH = Pattern.compile("usmStrength(1X|3X)");
    private static final Pattern LCE_STRENGTH = Pattern.compile("lceStrength(Face)?");

    private NaturalConfig() {}

    /** Returns the stock json with the selected features turned off. */
    static String apply(String stockJson, boolean noAiDetail, boolean noLce) throws JSONException {
        JSONObject root = new JSONObject(stockJson);
        if (noAiDetail) {
            for (String section : ENHANCE_SECTIONS) {
                JSONObject object = root.optJSONObject(section);
                if (object == null) continue;
                // The section's own switch is the clean "off". Zeroing the blend weights is not the
                // same everywhere: where a weight is the share of the original image (lafa), zero
                // hands the frame to the network and the photo comes out dirty.
                if (object.has(ENHANCE_ENABLE)) {
                    object.put(ENHANCE_ENABLE, 0);
                } else {
                    zeroMatching(object, ENHANCE_WEIGHT);
                }
            }
            zeroMatching(root.optJSONObject(TMC_SECTION), USM_STRENGTH);
        }
        if (noLce) {
            zeroMatching(root.optJSONObject(TMC_SECTION), LCE_STRENGTH);
        }
        return root.toString();
    }

    /** Zeroes every value, at any depth, whose key matches. */
    private static void zeroMatching(Object node, Pattern key) throws JSONException {
        if (node instanceof JSONObject) {
            JSONObject object = (JSONObject) node;
            Iterator<String> keys = object.keys();
            while (keys.hasNext()) {
                String name = keys.next();
                Object value = object.get(name);
                if (key.matcher(name).matches()) {
                    object.put(name, zeroed(value));
                } else {
                    zeroMatching(value, key);
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0; i < array.length(); i++) {
                zeroMatching(array.get(i), key);
            }
        }
    }

    private static Object zeroed(Object value) throws JSONException {
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            JSONArray result = new JSONArray();
            for (int i = 0; i < array.length(); i++) {
                result.put(zeroed(array.get(i)));
            }
            return result;
        }
        return value instanceof Integer || value instanceof Long ? (Object) 0 : (Object) 0.0;
    }
}
