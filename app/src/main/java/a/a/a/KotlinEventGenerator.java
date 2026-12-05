package a.a.a;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.EventBean;
import com.besome.sketch.beans.ProjectFileBean;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import mod.hey.studios.project.ProjectSettings;
import mod.pranav.viewbinding.ViewBindingBuilder;

/**
 * Kotlin version of the event code that {@link Hx} / {@link Lx#getEventCode(String, String, String)} /
 * {@link Lx#getListenerCode(String, String, String)} generate for Java projects.
 * <p>
 * Widget events (onClick, onLongClick, onCheckedChange, TextWatcher, SeekBar, Spinner, ListView,
 * WebView, TabLayout, ViewPager, ...) become Kotlin listeners (lambdas or {@code object :}
 * expressions) and Activity events (onBackPressed, onStart, onResume, ...) become Kotlin
 * {@code override fun}s.
 * <p>
 * Logic blocks generate Java only, so event bodies are left empty for the user's Kotlin code.
 */
public class KotlinEventGenerator {

    private static final String EOL = Jx.EOL;

    /**
     * Activity events supported in Kotlin, in the order they're written in the class.
     */
    private static final List<String> ACTIVITY_EVENTS = Arrays.asList(
            "Import", "onPostCreate", "onStart", "onResume", "onPause", "onStop", "onDestroy",
            "onActivityResult", "onBackPressed", "onSaveInstanceState", "onRestoreInstanceState",
            "onCreateOptionsMenu", "onOptionsItemSelected",
            "onCreateContextMenu", "onContextItemSelected", "onTabLayoutNewTabAdded");

    private static final List<String> FRAGMENT_EVENTS = Arrays.asList(
            "Import", "onStart", "onResume", "onPause", "onStop", "onDestroy",
            "onActivityResult", "onSaveInstanceState", "onCreateOptionsMenu", "onOptionsItemSelected",
            "onCreateContextMenu", "onContextItemSelected", "onTabLayoutNewTabAdded");

    private final ProjectFileBean projectFileBean;
    private final eC projectDataManager;
    private final boolean isViewBindingEnabled;
    private final boolean isFragment;

    private final Set<String> imports = new LinkedHashSet<>();
    /**
     * target reference -> (listener group -> (event name -> body))
     */
    private final Map<String, Map<String, Map<String, String>>> widgetEvents = new LinkedHashMap<>();
    /**
     * event name -> body
     */
    private final Map<String, String> activityEvents = new LinkedHashMap<>();
    private final List<String> notGenerated = new ArrayList<>();

    public KotlinEventGenerator(ProjectFileBean projectFileBean, eC projectDataManager) {
        this.projectFileBean = projectFileBean;
        this.projectDataManager = projectDataManager;
        isViewBindingEnabled = ProjectSettings.SETTING_GENERIC_VALUE_TRUE.equals(
                new ProjectSettings(projectDataManager.a).getValue(ProjectSettings.SETTING_ENABLE_VIEWBINDING,
                        ProjectSettings.SETTING_GENERIC_VALUE_FALSE));
        isFragment = projectFileBean.fileName.contains("_fragment");
        collectEvents();
    }

    // ------------------------------------------------------------------ collecting

    private void collectEvents() {
        String javaName = projectFileBean.getJavaName();
        ArrayList<EventBean> events = projectDataManager.g(javaName);
        HashMap<String, ArrayList<BlockBean>> blocks = projectDataManager.b(javaName);
        if (events == null) return;
        for (EventBean event : events) {
            String body = getBody(blocks, event.targetId, event.eventName);
            switch (event.eventType) {
                case EventBean.EVENT_TYPE_VIEW -> addWidgetEvent(getViewRef(event.targetId), event.targetId, event.eventName, body);
                case EventBean.EVENT_TYPE_DRAWER_VIEW -> addWidgetEvent(getDrawerViewRef(event.targetId), event.targetId, event.eventName, body);
                case EventBean.EVENT_TYPE_ACTIVITY -> {
                    if ("initializeLogic".equals(event.eventName)) break; // onCreate, handled by the template
                    if (isSupportedActivityEvent(event.eventName)) {
                        activityEvents.put(event.eventName, body);
                    } else {
                        notGenerated.add(event.eventName);
                    }
                }
                default -> notGenerated.add(event.targetId + " " + event.eventName.trim());
            }
        }
    }

    private boolean isSupportedActivityEvent(String eventName) {
        return (isFragment ? FRAGMENT_EVENTS : ACTIVITY_EVENTS).contains(eventName);
    }

    private void addWidgetEvent(String ref, String targetId, String eventName, String body) {
        String group = getListenerGroup(eventName);
        if (group == null) {
            notGenerated.add(targetId + " " + eventName.trim());
            return;
        }
        widgetEvents.computeIfAbsent(ref, k -> new LinkedHashMap<>())
                .computeIfAbsent(group, k -> new LinkedHashMap<>())
                .put(eventName.trim(), body);
    }

    private static String getBody(HashMap<String, ArrayList<BlockBean>> blocks, String targetId, String eventName) {
        if (blocks == null) return "";
        ArrayList<BlockBean> eventBlocks = blocks.get(targetId + "_" + eventName);
        if (eventBlocks == null || eventBlocks.isEmpty()) return "";
        return "// This event has " + eventBlocks.size() + " Java block(s) that are not converted to Kotlin yet";
    }

    private String getViewRef(String targetId) {
        if (isViewBindingEnabled) {
            return "binding." + ViewBindingBuilder.generateParameterFromId(targetId);
        }
        return KotlinActivityGenerator.escape(targetId);
    }

    private String getDrawerViewRef(String targetId) {
        String rawId = targetId.startsWith("_drawer_") ? targetId.substring("_drawer_".length()) : targetId;
        if (isViewBindingEnabled) {
            return "binding.drawer." + ViewBindingBuilder.generateParameterFromId(rawId);
        }
        return KotlinActivityGenerator.escape("_drawer_" + rawId);
    }

    /**
     * @return The listener an event belongs to, or null if the event isn't supported in Kotlin yet
     */
    static String getListenerGroup(String eventName) {
        return switch (eventName.trim()) {
            case "onClick" -> "click";
            case "onLongClick" -> "longClick";
            case "onCheckedChange" -> "checked";
            case "onTextChanged", "beforeTextChanged", "afterTextChanged" -> "textWatcher";
            case "onProgressChanged", "onStartTrackingTouch", "onStopTrackingTouch" -> "seekBar";
            case "onItemSelected", "onNothingSelected" -> "itemSelected";
            case "onItemClicked" -> "itemClick";
            case "onItemLongClicked" -> "itemLongClick";
            case "onPageStarted", "onPageFinished" -> "webViewClient";
            case "onDateChange" -> "calendar";
            case "onSwipeRefreshLayout" -> "refresh";
            case "onRatingChanged" -> "rating";
            case "onTimeChanged" -> "time";
            case "onDateChanged" -> "datePicker";
            case "onPrepared" -> "videoPrepared";
            case "onError" -> "videoError";
            case "onCompletion" -> "videoCompletion";
            case "onQueryTextSubmit", "onQueryTextChanged" -> "searchView";
            case "onScrollChanged", "onScrolled" -> "listScroll";
            case "onRecyclerScrollChanged", "onRecyclerScrolled" -> "recyclerScroll";
            case "onPageScrolled", "onPageSelected", "onPageChanged" -> "viewPager";
            case "onTabSelected", "onTabUnselected", "onTabReselected" -> "tabLayout";
            case "onNavigationItemSelected" -> "bottomNavigation";
            default -> null;
        };
    }

    // ------------------------------------------------------------------ results

    public Set<String> getImports() {
        return imports;
    }

    public boolean hasActivityEvent(String eventName) {
        return activityEvents.containsKey(eventName);
    }

    /**
     * @return Listener code for every widget event, to be added to {@code initialize()}
     */
    public List<String> generateWidgetEvents() {
        List<String> result = new ArrayList<>();
        for (Map.Entry<String, Map<String, Map<String, String>>> target : widgetEvents.entrySet()) {
            for (Map.Entry<String, Map<String, String>> group : target.getValue().entrySet()) {
                result.add(generateListener(target.getKey(), group.getKey(), group.getValue()));
            }
        }
        return result;
    }

    /**
     * @return Comment lines about events that couldn't be generated in Kotlin, or an empty String
     */
    public String generateNotGeneratedComment() {
        if (notGenerated.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("// Events not available in Kotlin projects yet:").append(EOL);
        for (String event : notGenerated) {
            sb.append("// - ").append(event).append(EOL);
        }
        return sb.toString();
    }

    /**
     * @param extraLines Additional statements per lifecycle event (e.g. MapView forwarding)
     * @return All Activity event overrides
     */
    public String generateActivityEvents(Map<String, List<String>> extraLines) {
        StringBuilder sb = new StringBuilder();
        for (String eventName : isFragment ? FRAGMENT_EVENTS : ACTIVITY_EVENTS) {
            boolean hasUserEvent = activityEvents.containsKey(eventName);
            List<String> extra = extraLines.getOrDefault(eventName, Collections.emptyList());
            if (!hasUserEvent && extra.isEmpty()) continue;
            if (eventName.equals("Import")) continue; // Kotlin imports are written at the top of the file
            String body = hasUserEvent ? activityEvents.get(eventName) : null;
            sb.append(EOL).append(generateActivityEvent(eventName, body, extra));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ code templates

    private static String join(String... lines) {
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (line == null || line.isEmpty()) continue;
            sb.append(line).append(EOL);
        }
        return sb.toString();
    }

    private static String body(Map<String, String> events, String eventName) {
        String body = events.get(eventName);
        return body == null ? "" : body;
    }

    /**
     * Generates one Kotlin listener for a group of events of the same target.
     */
    String generateListener(String ref, String group, Map<String, String> events) {
        switch (group) {
            case "click":
                return join(ref + ".setOnClickListener { _view ->", body(events, "onClick"), "}");
            case "longClick":
                return join(ref + ".setOnLongClickListener { _view ->", body(events, "onLongClick"), "true", "}");
            case "checked":
                return join(ref + ".setOnCheckedChangeListener { _param1, _param2 ->",
                        "val _isChecked = _param2", body(events, "onCheckedChange"), "}");
            case "itemClick":
                return join(ref + ".setOnItemClickListener { _param1, _param2, _param3, _param4 ->",
                        "val _position = _param3", body(events, "onItemClicked"), "}");
            case "itemLongClick":
                return join(ref + ".setOnItemLongClickListener { _param1, _param2, _param3, _param4 ->",
                        "val _position = _param3", body(events, "onItemLongClicked"), "true", "}");
            case "calendar":
                return join(ref + ".setOnDateChangeListener { _param1, _param2, _param3, _param4 ->",
                        "val _year = _param2", "val _month = _param3", "val _day = _param4",
                        body(events, "onDateChange"), "}");
            case "refresh":
                return join(ref + ".setOnRefreshListener {", body(events, "onSwipeRefreshLayout"), "}");
            case "rating":
                return join(ref + ".setOnRatingBarChangeListener { _ratingBar, _value, _fromUser ->",
                        body(events, "onRatingChanged"), "}");
            case "time":
                return join(ref + ".setOnTimeChangedListener { _timePicker, _hour, _minute ->",
                        body(events, "onTimeChanged"), "}");
            case "datePicker":
                imports.add("java.util.Calendar");
                return join("val " + safeName(ref) + "_calendar = Calendar.getInstance()",
                        ref + ".init(" + safeName(ref) + "_calendar.get(Calendar.YEAR), " + safeName(ref) + "_calendar.get(Calendar.MONTH), "
                                + safeName(ref) + "_calendar.get(Calendar.DAY_OF_MONTH)) { _datePicker, _year, _month, _day ->",
                        body(events, "onDateChanged"), "}");
            case "videoPrepared":
                return join(ref + ".setOnPreparedListener { _mediaPlayer ->", body(events, "onPrepared"), "}");
            case "videoError":
                return join(ref + ".setOnErrorListener { _mediaPlayer, _what, _extra ->", body(events, "onError"), "true", "}");
            case "videoCompletion":
                return join(ref + ".setOnCompletionListener { _mediaPlayer ->", body(events, "onCompletion"), "}");
            case "bottomNavigation":
                return join(ref + ".setOnItemSelectedListener { item ->", "val _itemId = item.itemId",
                        body(events, "onNavigationItemSelected"), "true", "}");
            case "textWatcher":
                imports.add("android.text.Editable");
                imports.add("android.text.TextWatcher");
                return join(ref + ".addTextChangedListener(object : TextWatcher {",
                        "override fun onTextChanged(_param1: CharSequence?, _param2: Int, _param3: Int, _param4: Int) {",
                        "val _charSeq = _param1.toString()", body(events, "onTextChanged"), "}", "",
                        "override fun beforeTextChanged(_param1: CharSequence?, _param2: Int, _param3: Int, _param4: Int) {",
                        body(events, "beforeTextChanged"), "}", "",
                        "override fun afterTextChanged(_param1: Editable?) {",
                        body(events, "afterTextChanged"), "}",
                        "})");
            case "seekBar":
                return join(ref + ".setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {",
                        "override fun onProgressChanged(_param1: SeekBar?, _param2: Int, _param3: Boolean) {",
                        "val _progressValue = _param2", body(events, "onProgressChanged"), "}",
                        "override fun onStartTrackingTouch(_param1: SeekBar?) {",
                        body(events, "onStartTrackingTouch"), "}",
                        "override fun onStopTrackingTouch(_param2: SeekBar?) {",
                        body(events, "onStopTrackingTouch"), "}",
                        "})");
            case "itemSelected":
                return join(ref + ".setOnItemSelectedListener(object : AdapterView.OnItemSelectedListener {",
                        "override fun onItemSelected(_param1: AdapterView<*>?, _param2: View?, _param3: Int, _param4: Long) {",
                        "val _position = _param3", body(events, "onItemSelected"), "}",
                        "override fun onNothingSelected(_param1: AdapterView<*>?) {",
                        body(events, "onNothingSelected"), "}",
                        "})");
            case "webViewClient": {
                imports.add("android.graphics.Bitmap");
                imports.add("android.webkit.WebView");
                imports.add("android.webkit.WebViewClient");
                StringBuilder sb = new StringBuilder(ref + ".setWebViewClient(object : WebViewClient() {" + EOL);
                if (events.containsKey("onPageStarted")) {
                    sb.append(join("override fun onPageStarted(_param1: WebView?, _param2: String?, _param3: Bitmap?) {",
                            "val _url = _param2", body(events, "onPageStarted"),
                            "super.onPageStarted(_param1, _param2, _param3)", "}"));
                }
                if (events.containsKey("onPageFinished")) {
                    sb.append(join("override fun onPageFinished(_param1: WebView?, _param2: String?) {",
                            "val _url = _param2", body(events, "onPageFinished"),
                            "super.onPageFinished(_param1, _param2)", "}"));
                }
                sb.append("})").append(EOL);
                return sb.toString();
            }
            case "searchView":
                return join(ref + ".setOnQueryTextListener(object : SearchView.OnQueryTextListener {",
                        "override fun onQueryTextSubmit(_charSeq: String?): Boolean {",
                        body(events, "onQueryTextSubmit"), "return true", "}",
                        "override fun onQueryTextChange(_charSeq: String?): Boolean {",
                        body(events, "onQueryTextChanged"), "return true", "}",
                        "})");
            case "listScroll":
                return join(ref + ".setOnScrollListener(object : AbsListView.OnScrollListener {",
                        "override fun onScrollStateChanged(abs: AbsListView?, _scrollState: Int) {",
                        body(events, "onScrollChanged"), "}",
                        "override fun onScroll(abs: AbsListView?, _firstVisibleItem: Int, _visibleItemCount: Int, _totalItemCount: Int) {",
                        body(events, "onScrolled"), "}",
                        "})");
            case "recyclerScroll":
                imports.add("androidx.recyclerview.widget.RecyclerView");
                return join(ref + ".addOnScrollListener(object : RecyclerView.OnScrollListener() {",
                        "override fun onScrollStateChanged(recyclerView: RecyclerView, _scrollState: Int) {",
                        "super.onScrollStateChanged(recyclerView, _scrollState)", body(events, "onRecyclerScrollChanged"), "}",
                        "override fun onScrolled(recyclerView: RecyclerView, _offsetX: Int, _offsetY: Int) {",
                        "super.onScrolled(recyclerView, _offsetX, _offsetY)", body(events, "onRecyclerScrolled"), "}",
                        "})");
            case "viewPager":
                imports.add("androidx.viewpager.widget.ViewPager");
                return join(ref + ".addOnPageChangeListener(object : ViewPager.OnPageChangeListener {",
                        "override fun onPageScrolled(_position: Int, _positionOffset: Float, _positionOffsetPixels: Int) {",
                        body(events, "onPageScrolled"), "}",
                        "override fun onPageSelected(_position: Int) {",
                        body(events, "onPageSelected"), "}",
                        "override fun onPageScrollStateChanged(_scrollState: Int) {",
                        body(events, "onPageChanged"), "}",
                        "})");
            case "tabLayout":
                imports.add("com.google.android.material.tabs.TabLayout");
                return join(ref + ".addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {",
                        "override fun onTabSelected(tab: TabLayout.Tab) {",
                        "val _position = tab.position", body(events, "onTabSelected"), "}",
                        "override fun onTabUnselected(tab: TabLayout.Tab) {",
                        "val _position = tab.position", body(events, "onTabUnselected"), "}",
                        "override fun onTabReselected(tab: TabLayout.Tab) {",
                        "val _position = tab.position", body(events, "onTabReselected"), "}",
                        "})");
            default:
                return "// " + ref + ": " + group + " is not available in Kotlin yet" + EOL;
        }
    }

    private static String safeName(String ref) {
        return "_" + ref.replace("binding.", "").replace("`", "").replace(".", "_");
    }

    /**
     * @param body  The user's event body, or null if there's no user event (only extra lines)
     * @param extra Additional statements, e.g. MapView lifecycle forwarding
     */
    String generateActivityEvent(String eventName, String body, List<String> extra) {
        String userBody = body == null ? "" : body;
        StringBuilder extraCode = new StringBuilder();
        for (String line : extra) extraCode.append(line).append(EOL);
        String extras = extraCode.toString().trim();
        return switch (eventName) {
            case "onPostCreate" -> join("override fun onPostCreate(savedInstanceState: Bundle?) {",
                    "super.onPostCreate(savedInstanceState)", extras, userBody, "}");
            case "onStart", "onResume", "onPause", "onStop", "onDestroy" -> join("override fun " + eventName + "() {",
                    "super." + eventName + "()", extras, userBody, "}");
            case "onBackPressed" -> body == null
                    ? join("@Deprecated(\"Deprecated in Java\")", "override fun onBackPressed() {", extras, "}")
                    : join("@Deprecated(\"Deprecated in Java\")", "override fun onBackPressed() {",
                    "// Call finish() to close this screen", userBody, "}");
            case "Import" -> join("// Add your Kotlin imports at the top of the file, e.g.:",
                    "// import java.util.Calendar", userBody);
            case "onActivityResult" -> join("@Deprecated(\"Deprecated in Java\")",
                    "override fun onActivityResult(_requestCode: Int, _resultCode: Int, _data: Intent?) {",
                    "super.onActivityResult(_requestCode, _resultCode, _data)", userBody, "}");
            case "onTabLayoutNewTabAdded" -> join("fun onTabLayoutNewTabAdded(_position: Int): CharSequence {",
                    userBody, "return \"\"", "}");
            case "onSaveInstanceState" -> join("override fun onSaveInstanceState(outState: Bundle) {",
                    userBody, "super.onSaveInstanceState(outState)", "}");
            case "onRestoreInstanceState" -> join("override fun onRestoreInstanceState(savedInstanceState: Bundle) {",
                    userBody, "super.onRestoreInstanceState(savedInstanceState)", "}");
            case "onCreateOptionsMenu" -> isFragment
                    ? join("@Deprecated(\"Deprecated in Java\")",
                    "override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {",
                    userBody, "super.onCreateOptionsMenu(menu, inflater)", "}")
                    : join("override fun onCreateOptionsMenu(menu: Menu): Boolean {",
                    userBody, "return super.onCreateOptionsMenu(menu)", "}");
            case "onOptionsItemSelected" -> join("override fun onOptionsItemSelected(item: MenuItem): Boolean {",
                    "val _id = item.itemId", "val _title = item.title.toString()",
                    userBody, "return super.onOptionsItemSelected(item)", "}");
            case "onCreateContextMenu" -> join("override fun onCreateContextMenu(menu: ContextMenu, view: View, menuInfo: ContextMenu.ContextMenuInfo?) {",
                    userBody, "super.onCreateContextMenu(menu, view, menuInfo)", "}");
            case "onContextItemSelected" -> join("override fun onContextItemSelected(item: MenuItem): Boolean {",
                    userBody, "return super.onContextItemSelected(item)", "}");
            default -> "// " + eventName + " is not available in Kotlin yet" + EOL;
        };
    }

    // ------------------------------------------------------------------ logic editor preview

    /**
     * Kotlin code of one event, shown by the Logic editor's "Show source code" button in Kotlin
     * projects.
     */
    public String generateEventPreview(String targetId, String eventName) {
        String code;
        if ("initializeLogic".equals(eventName)) {
            code = isFragment
                    ? join("private fun initializeLogic(savedInstanceState: Bundle?, _view: View) {", "}")
                    : join("private fun initializeLogic(savedInstanceState: Bundle?) {", "}");
        } else if ("moreBlock".equals(eventName)) {
            code = join("// More Blocks are not available in Kotlin projects yet");
        } else {
            EventBean bean = null;
            ArrayList<EventBean> events = projectDataManager.g(projectFileBean.getJavaName());
            if (events != null) {
                for (EventBean event : events) {
                    if (event.targetId.equals(targetId) && event.eventName.equals(eventName)) {
                        bean = event;
                        break;
                    }
                }
            }
            String body = getBody(projectDataManager.b(projectFileBean.getJavaName()), targetId, eventName);
            int type = bean != null ? bean.eventType
                    : targetId.equals(eventName) ? EventBean.EVENT_TYPE_ACTIVITY : EventBean.EVENT_TYPE_VIEW;
            String group = getListenerGroup(eventName);
            if (type == EventBean.EVENT_TYPE_ACTIVITY) {
                code = isSupportedActivityEvent(eventName)
                        ? generateActivityEvent(eventName, body, Collections.emptyList())
                        : join("// " + eventName + " is not available in Kotlin projects yet");
            } else if ((type == EventBean.EVENT_TYPE_VIEW || type == EventBean.EVENT_TYPE_DRAWER_VIEW) && group != null) {
                String ref = type == EventBean.EVENT_TYPE_DRAWER_VIEW ? getDrawerViewRef(targetId) : getViewRef(targetId);
                Map<String, String> single = new LinkedHashMap<>();
                single.put(eventName.trim(), body);
                code = generateListener(ref, group, single);
            } else {
                code = join("// " + targetId + " " + eventName.trim() + " is not available in Kotlin projects yet");
            }
        }
        return Lx.j(code, false);
    }
}
