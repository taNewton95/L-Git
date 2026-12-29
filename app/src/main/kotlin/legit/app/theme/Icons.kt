package legit.app.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The app's icons, on a 24 by 24 grid. Most are filled; the file status symbols are strokes, so they read as bold. */
object Icons {
    val Search = filled(
        "Search",
        "M15.5 14h-.79l-.28-.27A6.47 6.47 0 0 0 16 9.500 6.500 6.500 0 1 0 9.500 16c1.610 0 3.090-.590 4." +
            "230-1.570l.270.280v.790l5 4.990L20.490 19l-4.990-5zm-6 0C7.010 14 5 11.990 5 9.500S7.010 5 9.500" +
            " 5 14 7.010 14 9.500 11.990 14 9.500 14z",
    )
    val Cloud = filled(
        "Cloud",
        "M19.350 10.040A7.490 7.490 0 0 0 12 4C9.110 4 6.600 5.640 5.350 8.040A5.990 5.990 0 0 0 0 14c0 3" +
            ".310 2.690 6 6 6h13c2.760 0 5-2.240 5-5 0-2.640-2.050-4.780-4.650-4.960zM19 18H6c-2.210 0-4-1.79" +
            "0-4-4 0-2.050 1.530-3.760 3.560-3.970l1.070-.110.500-.950A5.470 5.470 0 0 1 12 6c2.620 0 4.880 1" +
            ".860 5.390 4.430l.300 1.500 1.530.110A2.980 2.980 0 0 1 22 15c0 1.650-1.350 3-3 3z",
    )
    /** This one, for what's here rather than on a remote. */
    val Computer = filled(
        "Computer",
        "M21 2H3c-1.100 0-2 .900-2 2v12c0 1.100.900 2 2 2h7v2H8v2h8v-2h-2v-2h7c1.100 0 2-.900 2-2V4c0-1.100-.900-2-2-2z" +
            "m0 14H3V4h18v12z",
    )
    val Tag = filled(
        "Tag",
        "M21.410 11.580l-9-9C12.050 2.220 11.550 2 11 2H4c-1.100 0-2 .900-2 2v7c0 .550.220 1.050.590 1.42" +
            "0l9 9c.360.360.860.580 1.410.580s1.050-.220 1.410-.590l7-7c.370-.360.590-.860.590-1.410s-.230-1." +
            "060-.590-1.420zM13 20.010 4 11V4h7l9 9-7 7.010zM5 6.500a1.500 1.500 0 1 0 3 0 1.500 1.500 0 1 0-" +
            "3 0z",
    )
    val Folder = filled(
        "Folder",
        "M9.170 6l2 2H20v10H4V6h5.170M10 4H4c-1.100 0-2 .900-2 2v12c0 1.100.900 2 2 2h16c1.100 0 2-.900 2" +
            "-2V8c0-1.100-.900-2-2-2h-8l-2-2z",
    )
    val DropDown = filled("DropDown", "M7 10l5 5 5-5z")
    val ChevronDown = filled("ChevronDown", "M16.590 8.590 12 13.170 7.410 8.590 6 10l6 6 6-6z")
    val ChevronRight = filled("ChevronRight", "M10 6 8.590 7.410 13.170 12l-4.580 4.590L10 18l6-6z")
    val ChevronLeft = filled("ChevronLeft", "M15.410 7.410 14 6l-6 6 6 6 1.410-1.410L10.830 12z")
    val ChevronUp = filled("ChevronUp", "M7.410 15.410 12 10.830l4.590 4.580L18 14l-6-6-6 6z")
    val Close = filled(
        "Close",
        "M19 6.410 17.590 5 12 10.590 6.410 5 5 6.410 10.590 12 5 17.590 6.410 19 12 13.410 17.590 19 19 " +
            "17.590 13.410 12z",
    )
    val Stash = filled(
        "Stash",
        "M19 3H5c-1.100 0-2 .900-2 2v14c0 1.100.900 2 2 2h14c1.100 0 2-.900 2-2V5c0-1.100-.900-2-2-2zm0 1" +
            "6H5v-3h3.560c.690 1.190 1.970 2 3.450 2s2.750-.810 3.450-2H19v3zm0-5h-4.990c0 1.100-.900 2-2 2s-" +
            "2-.900-2-2H5V5h14v9z",
    )
    val Settings = filled(
        "Settings",
        "M19.140 12.940c.040-.300.060-.610.060-.940 0-.320-.020-.640-.070-.940l2.030-1.580c.180-.140.230-" +
            ".410.120-.610l-1.920-3.320c-.120-.220-.370-.290-.590-.220l-2.390.960c-.500-.380-1.030-.700-1.620" +
            "-.940l-.360-2.540c-.040-.240-.240-.410-.480-.410h-3.840c-.240 0-.430.170-.470.410l-.360 2.540c-." +
            "590.240-1.130.570-1.620.940l-2.390-.960c-.220-.080-.470 0-.590.220L2.740 8.870c-.120.210-.080.47" +
            "0.120.610l2.030 1.580c-.050.300-.090.630-.090.940s.020.640.070.940l-2.030 1.580c-.180.140-.230.4" +
            "10-.120.610l1.920 3.320c.120.220.370.290.590.220l2.390-.960c.500.380 1.030.700 1.620.940l.360 2." +
            "540c.050.240.240.410.480.410h3.840c.240 0 .440-.170.470-.410l.360-2.540c.590-.240 1.130-.560 1.6" +
            "20-.940l2.390.960c.220.080.470 0 .590-.220l1.920-3.320c.120-.220.070-.470-.120-.610l-2.010-1.580" +
            "zM12 15.600c-1.980 0-3.600-1.620-3.600-3.600s1.620-3.600 3.600-3.600 3.600 1.620 3.600 3.600-1.6" +
            "20 3.600-3.600 3.600z",
    )
    val Added = stroked("Added", 3.2f, "M12 4.500v15M4.500 12h15")
    val Deleted = stroked("Deleted", 3.2f, "M4.500 12h15")
    val Changed = stroked("Changed", 3.2f, "M3.500 15c1.500-6 5-6.500 8.500-3s7 3 8.500-3")
    val Renamed = stroked("Renamed", 3.2f, "M7.500 4.500 16.500 12l-9 7.500")
    val Conflicted = stroked("Conflicted", 3.2f, "M12 3.500v10M12 17.300v3.200")
    val Fetch = filled(
        "Fetch",
        "M17.650 6.350A7.960 7.960 0 0 0 12 4c-4.420 0-7.990 3.580-7.990 8s3.570 8 7.990 8c3.730 0 6.840-" +
            "2.550 7.730-6h-2.080A5.990 5.990 0 0 1 12 18c-3.310 0-6-2.690-6-6s2.690-6 6-6c1.660 0 3.140.690 " +
            "4.220 1.780L13 11h7V4l-2.350 2.350z",
    )
    val Pull = filled(
        "Pull",
        "M19 9h-4V3H9v6H5l7 7 7-7zm-8 2V5h2v6h1.170L12 13.170 9.830 11H11zm-6 7h14v2H5z",
    )
    val Push = filled(
        "Push",
        "M9 16h6v-6h4l-7-7-7 7h4v6zm3-10.170L14.170 8H13v6h-2V8H9.830L12 5.830zM5 18h14v2H5z",
    )
    val Stage = filled("Stage", "M20 12l-1.410-1.410L13 16.170V4h-2v12.170l-5.580-5.590L4 12l8 8 8-8z")
    val Unstage = filled("Unstage", "M4 12l1.410 1.410L11 7.830V20h2V7.830l5.580 5.590L20 12l-8-8-8 8z")
    val Pop = filled(
        "Pop",
        "M19 3H5c-1.100 0-2 .900-2 2v14c0 1.100.900 2 2 2h14c1.100 0 2-.900 2-2V5c0-1.100-.900-2-2-2zm0 16H5v-3h3.560" +
            "c.690 1.190 1.970 2 3.450 2s2.750-.810 3.450-2H19v3zm0-5h-4.990c0 1.100-.900 2-2 2s-2-.900-2-2H5V5h14v9z" +
            "M11 13V9.500H8.500L12 6l3.500 3.500H13V13z",
    )
    val Warning = filled(
        "Warning",
        "M12 5.990 19.530 19H4.470L12 5.990M12 2 1 21h22L12 2zm1 14h-2v2h2v-2zm0-6h-2v4h2v-4z",
    )
    val Issue = filled(
        "Issue",
        "M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20zm0 18a8 8 0 1 1 0-16 8 8 0 0 1 0 16zM12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6z",
    )
    val Ahead = stroked("Ahead", 3f, "M12 20V5M5 11.500 12 4.500l7 7")
    val Behind = stroked("Behind", 3f, "M12 4v15M5 12.500l7 7 7-7")
    val Check = stroked("Check", 3.2f, "M4 12.500l5.500 5.500L20 7")
    val Shown = filled("Shown", EYE)
    val Hidden = icon("Hidden") {
        addPath(addPathNodes(EYE), PathFillType.EvenOdd, fill = SolidColor(Color.Black))
        addPath(addPathNodes("M4 3.500l16 17"), stroke = SolidColor(Color.Black), strokeLineWidth = 2f)
    }
    val Merge = stroked(
        "Merge",
        2f,
        "M5 5a2 2 0 1 0 4 0a2 2 0 1 0 -4 0M5 19a2 2 0 1 0 4 0a2 2 0 1 0 -4 0" +
            "M15 14a2 2 0 1 0 4 0a2 2 0 1 0 -4 0M7 7v10M7 7c0 5 4 7 8 7",
    )
    val Branch = stroked(
        "Branch",
        2f,
        "M5 5a2 2 0 1 0 4 0a2 2 0 1 0 -4 0M5 19a2 2 0 1 0 4 0a2 2 0 1 0 -4 0" +
            "M15 7a2 2 0 1 0 4 0a2 2 0 1 0 -4 0M7 7v10M17 9c0 4-10 3-10 7",
    )

    private const val EYE = "M12 5C7 5 2.730 8.110 1 12.500 2.730 16.890 7 20 12 20s9.270-3.110 11-7.500C21.270 8.110 17 5 12 5z" +
        "M12 18c-3.790 0-7.170-2.130-8.820-5.500C4.830 9.130 8.210 7 12 7s7.170 2.130 8.820 5.500C19.170 15.870 15.790 18 12 18z" +
        "M12 9a3.500 3.500 0 1 0 0 7 3.500 3.500 0 0 0 0-7z"

    private fun filled(name: String, path: String) = icon(name) {
        addPath(addPathNodes(path), PathFillType.EvenOdd, fill = SolidColor(Color.Black))
    }

    private fun stroked(name: String, width: Float, path: String) = icon(name) {
        addPath(addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = width)
    }

    private fun icon(name: String, content: ImageVector.Builder.() -> Unit) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply(content).build()
}
