package pro.sketchware.projects.create;

import androidx.annotation.Nullable;

import pro.sketchware.R;
import pro.sketchware.ai.agent.ProjectSeeder;

/**
 * Built-in starting points of the Create project page. Each one is a set of Android XML layouts and Java code in
 * the shape Sketchware generates; {@link ProjectSeeder} turns them into Designer views and real blocks.
 */
public final class StarterTemplates {

    public static final String BLANK = "blank";
    public static final String LOGIN = "login";
    public static final String BOTTOM_NAV = "bottom_nav";
    public static final String DRAWER = "drawer";
    public static final String LIST_DETAILS = "list_details";
    public static final String SETTINGS = "settings";

    public static final String[] ALL = {BLANK, LOGIN, BOTTOM_NAV, DRAWER, LIST_DETAILS, SETTINGS};

    private StarterTemplates() {
    }

    public static int title(String id) {
        return switch (id) {
            case LOGIN -> R.string.np_start_login;
            case BOTTOM_NAV -> R.string.np_start_bottom_nav;
            case DRAWER -> R.string.np_start_drawer;
            case LIST_DETAILS -> R.string.np_start_list_details;
            case SETTINGS -> R.string.np_start_settings;
            default -> R.string.np_start_blank;
        };
    }

    public static int description(String id) {
        return switch (id) {
            case LOGIN -> R.string.np_start_login_desc;
            case BOTTOM_NAV -> R.string.np_start_bottom_nav_desc;
            case DRAWER -> R.string.np_start_drawer_desc;
            case LIST_DETAILS -> R.string.np_start_list_details_desc;
            case SETTINGS -> R.string.np_start_settings_desc;
            default -> R.string.np_start_blank_desc;
        };
    }

    /** Fills the screens of a template into the plan (nothing for {@link #BLANK}). */
    public static void addTo(String id, ProjectSeeder.Plan plan) {
        switch (id) {
            case LOGIN -> login(plan);
            case BOTTOM_NAV -> bottomNav(plan);
            case DRAWER -> drawer(plan);
            case LIST_DETAILS -> listDetails(plan);
            case SETTINGS -> settings(plan);
            default -> {
            }
        }
    }

    @Nullable
    public static String fromAi(@Nullable String value) {
        if (value == null) return null;
        String v = value.trim().toLowerCase(java.util.Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (String id : ALL) if (id.equals(v)) return id;
        if (v.contains("login") || v.contains("auth")) return LOGIN;
        if (v.contains("bottom") || v.contains("tab")) return BOTTOM_NAV;
        if (v.contains("drawer") || v.contains("menu")) return DRAWER;
        if (v.contains("list") || v.contains("detail")) return LIST_DETAILS;
        if (v.contains("setting")) return SETTINGS;
        return null;
    }

    // ------------------------------------------------------------------ building blocks

    private static final String NS = " xmlns:android=\"http://schemas.android.com/apk/res/android\"";

    private static String root(String children) {
        return "<LinearLayout" + NS + "\n    android:layout_width=\"match_parent\"\n    android:layout_height=\"match_parent\"\n"
                + "    android:orientation=\"vertical\"\n    android:padding=\"16dp\">\n" + children + "</LinearLayout>\n";
    }

    private static String text(String id, String text, int sizeSp, boolean bold) {
        return "    <TextView\n        android:id=\"@+id/" + id + "\"\n        android:layout_width=\"match_parent\"\n"
                + "        android:layout_height=\"wrap_content\"\n        android:padding=\"8dp\"\n"
                + "        android:text=\"" + text + "\"\n        android:textSize=\"" + sizeSp + "sp\""
                + (bold ? "\n        android:textStyle=\"bold\"" : "") + " />\n";
    }

    private static String edit(String id, String hint, boolean password) {
        return "    <EditText\n        android:id=\"@+id/" + id + "\"\n        android:layout_width=\"match_parent\"\n"
                + "        android:layout_height=\"wrap_content\"\n        android:layout_marginTop=\"8dp\"\n"
                + "        android:padding=\"8dp\"\n        android:hint=\"" + hint + "\"\n        android:textSize=\"14sp\""
                + (password ? "\n        android:inputType=\"textPassword\"" : "\n        android:inputType=\"text\"") + " />\n";
    }

    private static String button(String id, String text) {
        return "    <Button\n        android:id=\"@+id/" + id + "\"\n        android:layout_width=\"match_parent\"\n"
                + "        android:layout_height=\"wrap_content\"\n        android:layout_marginTop=\"8dp\"\n"
                + "        android:padding=\"8dp\"\n        android:text=\"" + text + "\"\n        android:textSize=\"14sp\" />\n";
    }

    private static String sw(String id, String text) {
        return "    <Switch\n        android:id=\"@+id/" + id + "\"\n        android:layout_width=\"match_parent\"\n"
                + "        android:layout_height=\"wrap_content\"\n        android:padding=\"8dp\"\n"
                + "        android:text=\"" + text + "\"\n        android:textSize=\"16sp\" />\n";
    }

    private static String activity(String name, String fields, String initialize, String logic) {
        return "package com.my.newproject;\n\n"
                + "import android.app.*;\nimport android.content.*;\nimport android.os.*;\nimport android.view.*;\n"
                + "import android.widget.*;\nimport androidx.appcompat.app.AppCompatActivity;\n\n"
                + "public class " + name + " extends AppCompatActivity {\n\n" + fields + "\n"
                + "    @Override\n    protected void onCreate(Bundle _savedInstanceState) {\n"
                + "        super.onCreate(_savedInstanceState);\n        setContentView(R.layout." + layoutOf(name) + ");\n"
                + "        initialize(_savedInstanceState);\n        initializeLogic();\n    }\n\n"
                + "    private void initialize(Bundle _savedInstanceState) {\n" + initialize + "    }\n\n"
                + "    private void initializeLogic() {\n" + logic + "    }\n}\n";
    }

    private static String layoutOf(String activityName) {
        String base = activityName.replaceFirst("Activity$", "");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (Character.isUpperCase(c) && i > 0) sb.append('_');
            sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    private static String click(String view, String body) {
        return "        " + view + ".setOnClickListener(new View.OnClickListener() {\n"
                + "            @Override\n            public void onClick(View _view) {\n" + body + "            }\n        });\n";
    }

    private static String find(String type, String id) {
        return "        " + id + " = findViewById(R.id." + id + ");\n";
    }

    // ------------------------------------------------------------------ templates

    private static void login(ProjectSeeder.Plan plan) {
        plan.layouts.put("main.xml", root(
                text("title", "Welcome back", 24, true)
                        + text("subtitle", "Sign in to continue", 14, false)
                        + edit("email", "Email", false)
                        + edit("password", "Password", true)
                        + button("login", "Sign in")
                        + text("forgot", "Forgot your password?", 13, false)));
        plan.layouts.put("home.xml", root(
                text("welcome", "Welcome!", 22, true)
                        + text("info", "You are signed in.", 14, false)
                        + button("logout", "Sign out")));
        plan.blocks.put("MainActivity.java", activity("MainActivity",
                "    private Intent intent = new Intent();\n    private EditText email;\n    private EditText password;\n"
                        + "    private Button login;\n    private TextView forgot;\n",
                find("EditText", "email") + find("EditText", "password") + find("Button", "login") + find("TextView", "forgot")
                        + click("login",
                        "                if (email.getText().toString().trim().equals(\"\") || password.getText().toString().equals(\"\")) {\n"
                                + "                    Toast.makeText(getApplicationContext(), \"Enter your email and password\", Toast.LENGTH_SHORT).show();\n"
                                + "                } else {\n"
                                + "                    intent.setClass(getApplicationContext(), HomeActivity.class);\n"
                                + "                    intent.putExtra(\"email\", email.getText().toString());\n"
                                + "                    startActivity(intent);\n"
                                + "                    finish();\n"
                                + "                }\n")
                        + click("forgot",
                        "                Toast.makeText(getApplicationContext(), \"A reset link will be sent to your email\", Toast.LENGTH_SHORT).show();\n"),
                ""));
        plan.blocks.put("HomeActivity.java", activity("HomeActivity",
                "    private Intent intent = new Intent();\n    private TextView welcome;\n    private Button logout;\n",
                find("TextView", "welcome") + find("Button", "logout")
                        + click("logout",
                        "                intent.setClass(getApplicationContext(), MainActivity.class);\n"
                                + "                startActivity(intent);\n"
                                + "                finish();\n"),
                "        welcome.setText(\"Welcome \" + getIntent().getStringExtra(\"email\"));\n"));
    }

    private static void bottomNav(ProjectSeeder.Plan plan) {
        String page = "    <LinearLayout\n        android:id=\"@+id/%1$s\"\n        android:layout_width=\"match_parent\"\n"
                + "        android:layout_height=\"match_parent\"\n        android:orientation=\"vertical\"\n"
                + "        android:padding=\"8dp\"%3$s>\n"
                + "        <TextView\n            android:id=\"@+id/%1$s_title\"\n            android:layout_width=\"match_parent\"\n"
                + "            android:layout_height=\"wrap_content\"\n            android:padding=\"8dp\"\n"
                + "            android:text=\"%2$s\"\n            android:textSize=\"22sp\"\n            android:textStyle=\"bold\" />\n"
                + "    </LinearLayout>\n";
        String tab = "        <Button\n            android:id=\"@+id/%1$s\"\n            android:layout_width=\"0dp\"\n"
                + "            android:layout_height=\"wrap_content\"\n            android:layout_weight=\"1\"\n"
                + "            android:padding=\"8dp\"\n            android:text=\"%2$s\"\n            android:textSize=\"13sp\" />\n";
        String xml = "<LinearLayout" + NS + "\n    android:layout_width=\"match_parent\"\n    android:layout_height=\"match_parent\"\n"
                + "    android:orientation=\"vertical\">\n"
                + "    <LinearLayout\n        android:id=\"@+id/content\"\n        android:layout_width=\"match_parent\"\n"
                + "        android:layout_height=\"0dp\"\n        android:layout_weight=\"1\"\n        android:orientation=\"vertical\">\n"
                + String.format(page, "page_home", "Home", "")
                + String.format(page, "page_search", "Search", "\n        android:visibility=\"gone\"")
                + String.format(page, "page_profile", "Profile", "\n        android:visibility=\"gone\"")
                + "    </LinearLayout>\n"
                + "    <LinearLayout\n        android:id=\"@+id/bottom_bar\"\n        android:layout_width=\"match_parent\"\n"
                + "        android:layout_height=\"wrap_content\"\n        android:orientation=\"horizontal\"\n        android:padding=\"4dp\">\n"
                + String.format(tab, "tab_home", "Home") + String.format(tab, "tab_search", "Search")
                + String.format(tab, "tab_profile", "Profile")
                + "    </LinearLayout>\n</LinearLayout>\n";
        plan.layouts.put("main.xml", xml);
        String show = "                page_home.setVisibility(View.%s);\n                page_search.setVisibility(View.%s);\n"
                + "                page_profile.setVisibility(View.%s);\n";
        plan.blocks.put("MainActivity.java", activity("MainActivity",
                "    private LinearLayout page_home;\n    private LinearLayout page_search;\n    private LinearLayout page_profile;\n"
                        + "    private Button tab_home;\n    private Button tab_search;\n    private Button tab_profile;\n",
                find("LinearLayout", "page_home") + find("LinearLayout", "page_search") + find("LinearLayout", "page_profile")
                        + find("Button", "tab_home") + find("Button", "tab_search") + find("Button", "tab_profile")
                        + click("tab_home", String.format(show, "VISIBLE", "GONE", "GONE"))
                        + click("tab_search", String.format(show, "GONE", "VISIBLE", "GONE"))
                        + click("tab_profile", String.format(show, "GONE", "GONE", "VISIBLE")),
                ""));
    }

    private static void drawer(ProjectSeeder.Plan plan) {
        plan.drawer = true;
        plan.layouts.put("main.xml", root(
                text("title", "Home", 24, true)
                        + text("hint", "Swipe from the edge or tap the menu button to open the drawer.", 14, false)));
        plan.layouts.put("_drawer_main.xml", root(
                text("drawer_header", "My App", 22, true)
                        + button("menu_home", "Home")
                        + button("menu_settings", "Settings")
                        + button("menu_about", "About")));
    }

    private static void listDetails(ProjectSeeder.Plan plan) {
        String[] items = {"First item", "Second item", "Third item", "Fourth item"};
        StringBuilder list = new StringBuilder(text("title", "Items", 24, true));
        for (int i = 0; i < items.length; i++) list.append(button("item" + (i + 1), items[i]));
        plan.layouts.put("main.xml", root(list.toString()));
        plan.layouts.put("details.xml", root(
                text("details_title", "Item", 24, true)
                        + text("details_body", "The details of the item are shown here.", 14, false)
                        + button("back", "Back")));
        StringBuilder fields = new StringBuilder("    private Intent intent = new Intent();\n");
        StringBuilder init = new StringBuilder();
        for (int i = 1; i <= items.length; i++) fields.append("    private Button item").append(i).append(";\n");
        for (int i = 1; i <= items.length; i++) init.append(find("Button", "item" + i));
        for (int i = 1; i <= items.length; i++) {
            init.append(click("item" + i,
                    "                intent.setClass(getApplicationContext(), DetailsActivity.class);\n"
                            + "                intent.putExtra(\"title\", \"" + items[i - 1] + "\");\n"
                            + "                startActivity(intent);\n"));
        }
        plan.blocks.put("MainActivity.java", activity("MainActivity", fields.toString(), init.toString(), ""));
        plan.blocks.put("DetailsActivity.java", activity("DetailsActivity",
                "    private TextView details_title;\n    private Button back;\n",
                find("TextView", "details_title") + find("Button", "back")
                        + click("back", "                finish();\n"),
                "        details_title.setText(getIntent().getStringExtra(\"title\"));\n"));
    }

    private static void settings(ProjectSeeder.Plan plan) {
        plan.layouts.put("main.xml", root(
                text("title", "Settings", 24, true)
                        + edit("name_edit", "Your name", false)
                        + sw("dark_switch", "Dark mode")
                        + sw("notify_switch", "Notifications")
                        + button("save", "Save")));
        plan.blocks.put("MainActivity.java", activity("MainActivity",
                "    private SharedPreferences sp;\n    private EditText name_edit;\n    private Switch dark_switch;\n"
                        + "    private Switch notify_switch;\n    private Button save;\n",
                find("EditText", "name_edit") + find("Switch", "dark_switch") + find("Switch", "notify_switch")
                        + find("Button", "save")
                        + "        sp = getSharedPreferences(\"settings\", Activity.MODE_PRIVATE);\n"
                        + click("save",
                        "                sp.edit().putString(\"name\", name_edit.getText().toString()).commit();\n"
                                + "                sp.edit().putString(\"dark\", dark_switch.isChecked() ? \"true\" : \"false\").commit();\n"
                                + "                sp.edit().putString(\"notify\", notify_switch.isChecked() ? \"true\" : \"false\").commit();\n"
                                + "                Toast.makeText(getApplicationContext(), \"Saved\", Toast.LENGTH_SHORT).show();\n"),
                "        name_edit.setText(sp.getString(\"name\", \"\"));\n"
                        + "        dark_switch.setChecked(sp.getString(\"dark\", \"\").equals(\"true\"));\n"
                        + "        notify_switch.setChecked(sp.getString(\"notify\", \"\").equals(\"true\"));\n"));
    }
}
