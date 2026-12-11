package local.jiege.hook.x10;

import local.jiege.hook.palette.PaletteCaptureMeta;

/**
 * Inserts the X10 palette capture algorithm into a capture algorithm list.
 *
 * <p>Only a thin alias: the insertion rule lives in {@link PaletteCaptureMeta#include}. The two
 * copies used to drift — this one lacked the hdr-transform boundary, so on the Muse path the
 * palette node landed after the HDR transform and the 10-bit buffer reached the hardware encoder.
 */
final class PaletteCaptureAlgorithms {
    static final String PALETTE = "aps_algo_color_palette";

    private PaletteCaptureAlgorithms() {}

    static String[] include(String[] algorithms) {
        return PaletteCaptureMeta.include(algorithms);
    }
}
