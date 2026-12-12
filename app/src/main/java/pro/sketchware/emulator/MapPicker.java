package pro.sketchware.emulator;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.FrameLayout;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.Locale;

import pro.sketchware.R;

/**
 * Picks a place on an OpenStreetMap map (Leaflet in a WebView, needs the internet): tap the map, then OK.
 */
public final class MapPicker {

    public interface Callback {
        void onPicked(double latitude, double longitude);
    }

    private MapPicker() {
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    public static void show(Activity activity, double startLat, double startLon, Callback callback) {
        double[] picked = {startLat, startLon};
        WebView web = new WebView(activity);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setUserAgentString(settings.getUserAgentString() + " SketchwareArena");
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void picked(double lat, double lon) {
                picked[0] = lat;
                picked[1] = lon;
            }
        }, "Picker");
        String html = "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<link rel='stylesheet' href='https://unpkg.com/leaflet@1.9.4/dist/leaflet.css'/>"
                + "<script src='https://unpkg.com/leaflet@1.9.4/dist/leaflet.js'></script>"
                + "<style>html,body,#m{margin:0;height:100%}#c{position:absolute;z-index:999;bottom:8px;left:8px;"
                + "background:#fff;padding:4px 8px;border-radius:6px;font:13px sans-serif}</style></head><body><div id='m'></div>"
                + "<div id='c'></div><script>"
                + String.format(Locale.US, "var s=[%f,%f];", startLat, startLon)
                + "var map=L.map('m').setView(s,12);"
                + "L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png',{maxZoom:19,attribution:'© OpenStreetMap'}).addTo(map);"
                + "var mk=L.marker(s).addTo(map);function upd(ll){mk.setLatLng(ll);"
                + "document.getElementById('c').textContent=ll.lat.toFixed(5)+', '+ll.lng.toFixed(5);Picker.picked(ll.lat,ll.lng);}"
                + "upd(L.latLng(s[0],s[1]));map.on('click',function(e){upd(e.latlng);});</script></body></html>";
        web.loadDataWithBaseURL("https://sketchware-arena.local/", html, "text/html", "UTF-8", null);
        FrameLayout box = new FrameLayout(activity);
        int h = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 380, activity.getResources().getDisplayMetrics());
        box.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h));
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.emu_tools_location_map)
                .setView(box)
                .setPositiveButton(R.string.common_word_ok, (d, w) -> callback.onPicked(picked[0], picked[1]))
                .setNegativeButton(R.string.common_word_cancel, null)
                .setOnDismissListener(d -> web.destroy())
                .show();
    }
}
